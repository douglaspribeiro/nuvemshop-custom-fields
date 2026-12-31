package br.com.nuvemcustomfields.backup;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;

/**
 * Capture orchestration: flag + allowlist + per-store settings + storage must all be on
 * (fail-closed), one lease per store, page-by-page persistence with cursors for resume,
 * media deduplicated by SHA-256 per store, self-describing gzipped manifest in the
 * bucket. A 429 pauses this store (snapshot stays resumable, next attempt scheduled);
 * it never marks the previous good snapshot unusable and never fails permanently on
 * the first throttle.
 */
@Service
public class BackupCaptureService {

    private static final Logger LOGGER = LoggerFactory.getLogger(BackupCaptureService.class);
    private static final List<Entity> CAPTURE_ORDER = List.of(
            Entity.CATEGORY, Entity.PRODUCT, Entity.VARIANT, Entity.PRODUCT_IMAGE,
            Entity.PAGE, Entity.COUPON, Entity.CATEGORY_IMAGE, Entity.NATIVE_FIELD);

    public enum Outcome { COMPLETE, PARTIAL, THROTTLED, FAILED, SKIPPED_DISABLED, SKIPPED_LEASED }

    public record Result(Outcome outcome, String snapshotId, long itemCount, long mediaCount,
                         Map<Entity, BackupCapture.Coverage> coverage, Instant retryAt) { }

    private final BackupProperties properties;
    private final BackupSnapshotStore store;
    private final BackupObjectStorage storage;
    private final StoreRepository stores;
    private final NuvemshopBackupTransport transport;
    private final ObjectMapper json;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public BackupCaptureService(BackupProperties properties, BackupSnapshotStore store,
                                BackupObjectStorage storage, StoreRepository stores,
                                NuvemshopBackupTransport transport, ObjectMapper json) {
        this(properties, store, storage, stores, transport, json, Clock.systemUTC());
    }

    BackupCaptureService(BackupProperties properties, BackupSnapshotStore store,
                         BackupObjectStorage storage, StoreRepository stores,
                         NuvemshopBackupTransport transport, ObjectMapper json, Clock clock) {
        this.properties = properties;
        this.store = store;
        this.storage = storage;
        this.stores = stores;
        this.transport = transport;
        this.json = json;
        this.clock = clock;
    }

    /** Manual/scheduled capture for one store. Slot makes retries idempotent. */
    public Result capture(long storeId, String triggerKind, String slotKey) {
        if (!properties.capture().allows(storeId) || !storage.configured()) {
            return skipped(Outcome.SKIPPED_DISABLED);
        }
        var settings = store.settings(storeId).orElse(null);
        if (settings == null || !settings.captureEnabled()) {
            return skipped(Outcome.SKIPPED_DISABLED);
        }
        Store merchant = stores.findActiveByStoreId(storeId).orElse(null);
        if (merchant == null || merchant.getAccessToken() == null
                || merchant.getAccessToken().isBlank()) {
            return skipped(Outcome.SKIPPED_DISABLED);
        }
        return captureWithPlatform(merchant, settings, transport.platformFor(merchant),
                triggerKind, slotKey);
    }

    /** Seam for offline tests with a fake platform. */
    Result captureWithPlatform(Store merchant, BackupSnapshotStore.Settings settings,
                               BackupPlatform platform, String triggerKind, String slotKey) {
        long storeId = merchant.getStoreId();
        Instant now = clock.instant();
        String owner = "capture-" + UUID.randomUUID();
        if (!store.claimLease(storeId, owner, now, now.plus(properties.capture().lease()))) {
            return skipped(Outcome.SKIPPED_LEASED);
        }
        boolean completed = false;
        Instant nextCapture = now.plus(Duration.ofHours(settings.intervalHours()));
        try {
            var snapshot = store.createSnapshot(UUID.randomUUID().toString(), storeId, triggerKind,
                    slotKey, merchant.getStoreCurrency(), merchant.getStoreCountryCode(), now);
            if (snapshot.restorable()) {
                completed = true;
                return new Result("COMPLETE".equals(snapshot.status()) ? Outcome.COMPLETE : Outcome.PARTIAL,
                        snapshot.id(), snapshot.itemCount(), snapshot.mediaCount(),
                        readCoverage(snapshot.coverageJson()), null);
            }
            Result result = runCapture(merchant, settings, platform, snapshot);
            completed = result.outcome() == Outcome.COMPLETE || result.outcome() == Outcome.PARTIAL;
            if (result.outcome() == Outcome.THROTTLED && result.retryAt() != null) {
                nextCapture = result.retryAt();
            }
            return result;
        } finally {
            store.releaseLease(storeId, owner, nextCapture, completed, clock.instant());
        }
    }

    private Result runCapture(Store merchant, BackupSnapshotStore.Settings settings,
                              BackupPlatform platform, BackupSnapshotStore.Snapshot snapshot) {
        long storeId = merchant.getStoreId();
        Map<Entity, BackupCapture.Coverage> coverage = new EnumMap<>(readCoverage(snapshot.coverageJson()));
        Map<String, String> cursors = readCursors(snapshot.cursorsJson());
        long mediaCount = 0;
        try {
            for (Entity entity : CAPTURE_ORDER) {
                BackupCapture.Coverage done = coverage.get(entity);
                if (done != null && done != BackupCapture.Coverage.FAILED) continue;
                Capability capability = platform.capability(entity, Action.READ);
                if (!capability.supported()) {
                    coverage.put(entity, BackupCapture.Coverage.UNSUPPORTED);
                    persistProgress(snapshot.id(), coverage, cursors);
                    continue;
                }
                String cursor = cursors.get(entity.name());
                boolean missingMedia = false;
                do {
                    Page page = platform.readPage(entity, cursor);
                    for (Item item : page.items()) {
                        if (item.ref().entity() != entity || !capability.covers(item)) {
                            throw new IllegalStateException("capture item outside allowlist: " + entity);
                        }
                        String mediaSha = null;
                        if (item.media() != null) {
                            byte[] bytes = item.media().bytes();
                            mediaSha = NuvemshopBackupPlatform.sha256(bytes);
                            String key = BackupObjectStorage.mediaKey(
                                    properties.storage().prefix(), storeId, mediaSha);
                            // Upload before registering: a failed upload must not leave
                            // an index row pointing at a missing object. putIfAbsent is
                            // the dedup primitive (same store + hash stored once).
                            storage.putIfAbsent(key, bytes, contentType(item.media().filename()));
                            store.registerMedia(storeId, mediaSha, key, bytes.length,
                                    contentType(item.media().filename()), clock.instant());
                            mediaCount++;
                        } else if (entity == Entity.PRODUCT_IMAGE) {
                            missingMedia = true;
                        }
                        store.insertItem(snapshot.id(), storeId, new BackupSnapshotStore.StoredItem(
                                entity.name(), item.ref().id(), item.revision(),
                                item.url() == null ? null : item.url().toString(),
                                writeJson(item.fields()), writeJson(linksJson(item)),
                                mediaSha, item.media() == null ? null : item.media().filename()));
                    }
                    cursor = page.nextCursor();
                    if (cursor == null) cursors.remove(entity.name());
                    else cursors.put(entity.name(), cursor);
                    persistProgress(snapshot.id(), coverage, cursors);
                } while (cursor != null);
                coverage.put(entity, missingMedia
                        ? BackupCapture.Coverage.PARTIAL : BackupCapture.Coverage.COMPLETE);
                persistProgress(snapshot.id(), coverage, cursors);
            }
        } catch (NuvemshopBackupPlatform.Throttled throttled) {
            Instant retryAt = clock.instant().plus(throttled.retryAfter());
            store.finishSnapshot(snapshot.id(), "RUNNING", writeJson(coverageNames(coverage)),
                    store.itemCount(snapshot.id()), mediaCount, null, null, null, null,
                    retryAt, "THROTTLED");
            store.audit(storeId, "CAPTURE_THROTTLED", snapshot.id(), "THROTTLED", null, clock.instant());
            LOGGER.warn("backup.capture.throttled store_id={} snapshot_id={} retry_at={}",
                    storeId, snapshot.id(), retryAt);
            return new Result(Outcome.THROTTLED, snapshot.id(), store.itemCount(snapshot.id()),
                    mediaCount, Map.copyOf(coverage), retryAt);
        } catch (RuntimeException failure) {
            // Coverage declares the failure; the snapshot is not restorable and the
            // previous complete snapshot (if any) remains the merchant's copy.
            store.finishSnapshot(snapshot.id(), "FAILED", writeJson(coverageNames(coverage)),
                    store.itemCount(snapshot.id()), mediaCount, null, null, clock.instant(), null,
                    clock.instant().plus(properties.capture().retryBackoff()),
                    failure instanceof NuvemshopBackupPlatform.Forbidden ? "FORBIDDEN" : "CAPTURE_FAILED");
            store.audit(storeId, "CAPTURE_FAILED", snapshot.id(),
                    failure.getClass().getSimpleName(), null, clock.instant());
            LOGGER.warn("backup.capture.failed store_id={} snapshot_id={} error={}",
                    storeId, snapshot.id(), failure.getClass().getSimpleName());
            return new Result(Outcome.FAILED, snapshot.id(), store.itemCount(snapshot.id()),
                    mediaCount, Map.copyOf(coverage), null);
        }

        Instant finished = clock.instant();
        boolean partial = coverage.containsValue(BackupCapture.Coverage.PARTIAL)
                || coverage.containsValue(BackupCapture.Coverage.UNSUPPORTED);
        String status = partial ? "PARTIAL" : "COMPLETE";
        long itemCount = store.itemCount(snapshot.id());
        byte[] manifest = manifestGzip(merchant, snapshot, coverage, finished);
        String manifestKey = BackupObjectStorage.manifestKey(
                properties.storage().prefix(), storeId, snapshot.id());
        storage.putIfAbsent(manifestKey, manifest, "application/gzip");
        store.finishSnapshot(snapshot.id(), status, writeJson(coverageNames(coverage)),
                itemCount, mediaCount, manifestKey, NuvemshopBackupPlatform.sha256(manifest),
                finished, finished.plus(Duration.ofDays(settings.retentionDays())), null, null);
        store.audit(storeId, "CAPTURE_" + status, snapshot.id(), null, itemCount, finished);
        LOGGER.info("backup.capture.done store_id={} snapshot_id={} status={} items={} media={}",
                storeId, snapshot.id(), status, itemCount, mediaCount);
        return new Result(partial ? Outcome.PARTIAL : Outcome.COMPLETE, snapshot.id(),
                itemCount, mediaCount, Map.copyOf(coverage), null);
    }

    private Result skipped(Outcome outcome) {
        return new Result(outcome, null, 0, 0, Map.of(), null);
    }

    private void persistProgress(String snapshotId, Map<Entity, BackupCapture.Coverage> coverage,
                                 Map<String, String> cursors) {
        store.updateProgress(snapshotId, writeJson(coverageNames(coverage)), writeJson(cursors));
    }

    private Map<String, String> coverageNames(Map<Entity, BackupCapture.Coverage> coverage) {
        Map<String, String> names = new LinkedHashMap<>();
        coverage.forEach((entity, value) -> names.put(entity.name(), value.name()));
        return names;
    }

    private Map<Entity, BackupCapture.Coverage> readCoverage(String coverageJson) {
        Map<Entity, BackupCapture.Coverage> coverage = new EnumMap<>(Entity.class);
        if (coverageJson == null || coverageJson.isBlank()) return coverage;
        try {
            Map<String, String> names = json.readValue(coverageJson, new TypeReference<>() { });
            names.forEach((entity, value) -> coverage.put(
                    Entity.valueOf(entity), BackupCapture.Coverage.valueOf(value)));
        } catch (Exception ignored) {
            // Corrupt progress restarts coverage accounting; items stay deduplicated by PK.
        }
        return coverage;
    }

    private Map<String, String> readCursors(String cursorsJson) {
        if (cursorsJson == null || cursorsJson.isBlank()) return new LinkedHashMap<>();
        try {
            return new LinkedHashMap<>(json.readValue(cursorsJson, new TypeReference<>() { }));
        } catch (Exception ignored) {
            return new LinkedHashMap<>();
        }
    }

    private Map<String, List<Map<String, String>>> linksJson(Item item) {
        Map<String, List<Map<String, String>>> links = new LinkedHashMap<>();
        item.links().forEach((name, refs) -> links.put(name, refs.stream()
                .map(ref -> Map.of("entity", ref.entity().name(), "id", ref.id())).toList()));
        return links;
    }

    /** Self-describing manifest: enough to rebuild the index without MySQL. */
    private byte[] manifestGzip(Store merchant, BackupSnapshotStore.Snapshot snapshot,
                                Map<Entity, BackupCapture.Coverage> coverage, Instant finished) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("format", "nuvemcustomfields-backup");
        manifest.put("schemaVersion", 1);
        manifest.put("snapshotId", snapshot.id());
        manifest.put("storeId", merchant.getStoreId());
        manifest.put("currency", merchant.getStoreCurrency());
        manifest.put("country", merchant.getStoreCountryCode());
        manifest.put("startedAt", snapshot.startedAt().toString());
        manifest.put("finishedAt", finished.toString());
        manifest.put("coverage", coverageNames(coverage));
        manifest.put("items", store.items(snapshot.id()).stream().map(item -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", item.entity());
            row.put("id", item.externalId());
            row.put("revision", item.revision());
            row.put("url", item.url());
            row.put("fieldsJson", item.fieldsJson());
            row.put("linksJson", item.linksJson());
            row.put("mediaSha256", item.mediaSha256());
            row.put("mediaFilename", item.mediaFilename());
            return row;
        }).toList());
        try {
            byte[] raw = json.writeValueAsBytes(manifest);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
                gzip.write(raw);
            }
            return out.toByteArray();
        } catch (Exception failure) {
            throw new IllegalStateException("backup manifest failed", failure);
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception failure) {
            throw new IllegalStateException("backup json failed", failure);
        }
    }

    private static String contentType(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        return "application/octet-stream";
    }

    static String sha256Hex(String value) {
        return NuvemshopBackupPlatform.sha256(value.getBytes(StandardCharsets.UTF_8));
    }
}
