package br.com.nuvemcustomfields.backup;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Merchant-facing backup API under /admin/** (existing session + CSRF interceptors
 * apply; the store always comes from the session, never from a parameter, so one
 * merchant cannot reach another's snapshots). Capture and restore flags are
 * independent and fail-closed; restore itself lands in RC-3.4.1, so its endpoint
 * refuses explicitly instead of pretending. No UI in this milestone.
 */
@RestController
@RequestMapping("/admin/backup")
public class BackupController {

    private final BackupProperties properties;
    private final BackupSnapshotStore store;
    private final BackupCaptureService capture;
    private final BackupExportService export;
    private final Clock clock = Clock.systemUTC();

    public BackupController(BackupProperties properties, BackupSnapshotStore store,
                            BackupCaptureService capture, BackupExportService export) {
        this.properties = properties;
        this.store = store;
        this.capture = capture;
        this.export = export;
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status(HttpSession session) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        var settings = store.settings(storeId).orElse(null);
        return ResponseEntity.ok(Map.of(
                "captureEnabled", properties.capture().allows(storeId),
                "restoreEnabled", properties.restore().allows(storeId),
                "storeCaptureEnabled", settings != null && settings.captureEnabled(),
                "bestEffortAccepted", store.currentAcceptance(storeId,
                        properties.restore().termsVersion()).isPresent(),
                "termsVersion", properties.restore().termsVersion()));
    }

    @PostMapping("/settings")
    public ResponseEntity<Map<String, Object>> settings(HttpSession session,
                                                        @RequestParam boolean captureEnabled,
                                                        @RequestParam(defaultValue = "24") int intervalHours,
                                                        @RequestParam(defaultValue = "30") int retentionDays) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!properties.capture().allows(storeId)) return forbidden("capture_disabled");
        int interval = Math.clamp(intervalHours, 6, 24 * 7);
        int retention = Math.clamp(retentionDays, 7, 365);
        Instant now = clock.instant();
        store.saveSettings(storeId, captureEnabled, interval, retention,
                captureEnabled ? now : null, now);
        return ResponseEntity.ok(Map.of("captureEnabled", captureEnabled,
                "intervalHours", interval, "retentionDays", retention));
    }

    /** Records the merchant's explicit acceptance of the best-effort window. */
    @PostMapping("/best-effort-acceptance")
    public ResponseEntity<Map<String, Object>> acceptBestEffort(HttpSession session,
                                                                @RequestParam String confirmation) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!"ACEITO".equals(confirmation) && !"ACEPTO".equals(confirmation)) {
            return ResponseEntity.badRequest().body(Map.of("error", "confirmation_required"));
        }
        var acceptance = store.recordAcceptance(storeId, "store-session:" + storeId,
                properties.restore().termsVersion(), "MERCHANT_SESSION", clock.instant());
        return ResponseEntity.ok(Map.of("acceptedAt", acceptance.acceptedAt().toString(),
                "termsVersion", acceptance.termsVersion()));
    }

    @GetMapping("/snapshots")
    public ResponseEntity<List<Map<String, Object>>> snapshots(HttpSession session) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(store.snapshots(storeId, 50).stream().map(snapshot -> Map.<String, Object>of(
                "id", snapshot.id(),
                "status", snapshot.status(),
                "itemCount", snapshot.itemCount(),
                "mediaCount", snapshot.mediaCount(),
                "coverage", snapshot.coverageJson() == null ? "" : snapshot.coverageJson(),
                "startedAt", String.valueOf(snapshot.startedAt()),
                "finishedAt", String.valueOf(snapshot.finishedAt()),
                "restorable", snapshot.restorable())).toList());
    }

    @PostMapping("/snapshots")
    public ResponseEntity<Map<String, Object>> captureNow(HttpSession session) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!properties.capture().allows(storeId)) return forbidden("capture_disabled");
        String slot = "manual-" + clock.instant().toEpochMilli();
        var result = capture.capture(storeId, "MANUAL", slot);
        return ResponseEntity.ok(Map.of(
                "outcome", result.outcome().name(),
                "snapshotId", result.snapshotId() == null ? "" : result.snapshotId(),
                "itemCount", result.itemCount()));
    }

    /** Encrypted download; password travels in the POST body, never in a URL or log. */
    @PostMapping("/snapshots/{snapshotId}/export")
    public ResponseEntity<byte[]> export(HttpSession session, @PathVariable String snapshotId,
                                         @RequestParam String password) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        char[] passwordChars = password.toCharArray();
        try {
            var exported = export.export(storeId, snapshotId, passwordChars);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + exported.filename() + "\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(exported.encryptedBytes());
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().build();
        } catch (IllegalStateException unavailable) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        } finally {
            Arrays.fill(passwordChars, '\0');
        }
    }

    /** Restore is RC-3.4.1. Refuse explicitly, flag or no flag. */
    @PostMapping("/snapshots/{snapshotId}/restore")
    public ResponseEntity<Map<String, Object>> restore(HttpSession session,
                                                       @PathVariable String snapshotId) {
        Long storeId = storeId(session);
        if (storeId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!properties.restore().allows(storeId)) return forbidden("restore_disabled");
        return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED)
                .body(Map.of("error", "restore_not_available_in_this_release"));
    }

    private ResponseEntity<Map<String, Object>> forbidden(String code) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", code));
    }

    private static Long storeId(HttpSession session) {
        Object value = session == null ? null
                : session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        return value instanceof Long id ? id : null;
    }
}
