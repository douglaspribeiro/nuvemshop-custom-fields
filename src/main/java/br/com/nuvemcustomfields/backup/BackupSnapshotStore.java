package br.com.nuvemcustomfields.backup;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * JDBC persistence for BAL-01 (records + JdbcTemplate, cashback style). Snapshot items
 * and per-entity cursors are persisted page by page, so a capture interrupted by a
 * restart/429 resumes the same snapshot instead of starting over. Audit rows carry only
 * ids/counts/codes -- never catalog content, coupon codes or tokens.
 */
@Component
public class BackupSnapshotStore {

    public record Settings(long storeId, boolean captureEnabled, int intervalHours,
                           int retentionDays, Instant nextCaptureAt, Instant lastCompleteAt) { }

    public record Snapshot(String id, long storeId, String triggerKind, String slotKey,
                           String status, String coverageJson, String cursorsJson,
                           long itemCount, long mediaCount, String manifestKey,
                           Instant startedAt, Instant finishedAt, Instant expiresAt,
                           String failureCode) {
        public boolean restorable() {
            return "COMPLETE".equals(status) || "PARTIAL".equals(status);
        }
    }

    public record StoredItem(String entity, String externalId, String revision, String url,
                             String fieldsJson, String linksJson, String mediaSha256,
                             String mediaFilename) { }

    public record Acceptance(long id, long storeId, String acceptedBy, String termsVersion,
                             Instant acceptedAt) { }

    private final JdbcTemplate jdbc;

    public BackupSnapshotStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- settings / lease ----

    public Optional<Settings> settings(long storeId) {
        return jdbc.query("SELECT store_id, capture_enabled, interval_hours, retention_days,"
                        + " next_capture_at, last_complete_at FROM backup_store_settings WHERE store_id = ?",
                (rs, row) -> new Settings(rs.getLong(1), rs.getBoolean(2), rs.getInt(3), rs.getInt(4),
                        instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6))), storeId)
                .stream().findFirst();
    }

    public void saveSettings(long storeId, boolean captureEnabled, int intervalHours,
                             int retentionDays, Instant nextCaptureAt, Instant now) {
        int updated = jdbc.update("UPDATE backup_store_settings SET capture_enabled = ?,"
                        + " interval_hours = ?, retention_days = ?, next_capture_at = ?, updated_at = ?"
                        + " WHERE store_id = ?",
                captureEnabled, intervalHours, retentionDays, ts(nextCaptureAt), ts(now), storeId);
        if (updated == 0) {
            jdbc.update("INSERT INTO backup_store_settings (store_id, capture_enabled, interval_hours,"
                            + " retention_days, next_capture_at, created_at, updated_at)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    storeId, captureEnabled, intervalHours, retentionDays, ts(nextCaptureAt), ts(now), ts(now));
        }
    }

    /** Stores due for capture whose lease is free; caller still claims the lease. */
    public List<Long> dueStores(Instant now, int limit) {
        return jdbc.queryForList("SELECT store_id FROM backup_store_settings"
                        + " WHERE capture_enabled = TRUE AND next_capture_at IS NOT NULL"
                        + " AND next_capture_at <= ? AND (lease_expires_at IS NULL OR lease_expires_at <= ?)"
                        + " ORDER BY next_capture_at LIMIT ?",
                Long.class, ts(now), ts(now), limit);
    }

    /** One RUNNING capture/restore per store: conditional lease claim. */
    public boolean claimLease(long storeId, String owner, Instant now, Instant expiresAt) {
        return jdbc.update("UPDATE backup_store_settings SET lease_owner = ?, lease_expires_at = ?"
                        + " WHERE store_id = ? AND (lease_expires_at IS NULL OR lease_expires_at <= ?"
                        + " OR lease_owner = ?)",
                owner, ts(expiresAt), storeId, ts(now), owner) == 1;
    }

    public void releaseLease(long storeId, String owner, Instant nextCaptureAt, boolean completed,
                             Instant now) {
        jdbc.update("UPDATE backup_store_settings SET lease_owner = NULL, lease_expires_at = NULL,"
                        + " next_capture_at = ?, last_complete_at = CASE WHEN ? THEN ?"
                        + " ELSE last_complete_at END, updated_at = ?"
                        + " WHERE store_id = ? AND lease_owner = ?",
                ts(nextCaptureAt), completed, ts(now), ts(now), storeId, owner);
    }

    // ---- best-effort acceptance ----

    public Acceptance recordAcceptance(long storeId, String acceptedBy, String termsVersion,
                                       String source, Instant now) {
        jdbc.update("INSERT INTO backup_best_effort_acceptances"
                        + " (store_id, accepted_by, terms_version, source, accepted_at)"
                        + " VALUES (?, ?, ?, ?, ?)",
                storeId, acceptedBy, termsVersion, source, ts(now));
        Long id = jdbc.queryForObject("SELECT MAX(id) FROM backup_best_effort_acceptances"
                + " WHERE store_id = ?", Long.class, storeId);
        audit(storeId, "BEST_EFFORT_ACCEPTED", null, termsVersion, null, now);
        return new Acceptance(id == null ? 0 : id, storeId, acceptedBy, termsVersion, now);
    }

    public Optional<Acceptance> currentAcceptance(long storeId, String termsVersion) {
        return jdbc.query("SELECT id, store_id, accepted_by, terms_version, accepted_at"
                        + " FROM backup_best_effort_acceptances WHERE store_id = ?"
                        + " AND terms_version = ? AND revoked_at IS NULL"
                        + " ORDER BY accepted_at DESC LIMIT 1",
                (rs, row) -> new Acceptance(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        rs.getString(4), instant(rs.getTimestamp(5))), storeId, termsVersion)
                .stream().findFirst();
    }

    // ---- snapshots ----

    /** Idempotent by (store, slot): a repeated trigger returns the existing snapshot. */
    public Snapshot createSnapshot(String id, long storeId, String triggerKind, String slotKey,
                                   String currency, String locale, Instant now) {
        try {
            jdbc.update("INSERT INTO backup_snapshots (id, store_id, source_store_id, mode,"
                            + " trigger_kind, slot_key, status, schema_version, currency, locale, started_at)"
                            + " VALUES (?, ?, ?, 'SAME_STORE', ?, ?, 'RUNNING', 1, ?, ?, ?)",
                    id, storeId, storeId, triggerKind, slotKey, currency, locale, ts(now));
        } catch (DuplicateKeyException duplicate) {
            return snapshotBySlot(storeId, slotKey).orElseThrow(() -> duplicate);
        }
        return snapshot(id).orElseThrow();
    }

    public Optional<Snapshot> snapshot(String id) {
        return jdbc.query(snapshotSelect() + " WHERE id = ?", this::mapSnapshot, id)
                .stream().findFirst();
    }

    public Optional<Snapshot> snapshot(long storeId, String id) {
        return jdbc.query(snapshotSelect() + " WHERE store_id = ? AND id = ?",
                this::mapSnapshot, storeId, id).stream().findFirst();
    }

    public Optional<Snapshot> snapshotBySlot(long storeId, String slotKey) {
        return jdbc.query(snapshotSelect() + " WHERE store_id = ? AND slot_key = ?",
                this::mapSnapshot, storeId, slotKey).stream().findFirst();
    }

    public List<Snapshot> snapshots(long storeId, int limit) {
        return jdbc.query(snapshotSelect() + " WHERE store_id = ? ORDER BY started_at DESC LIMIT ?",
                this::mapSnapshot, storeId, limit);
    }

    private String snapshotSelect() {
        return "SELECT id, store_id, trigger_kind, slot_key, status, coverage_json, cursors_json,"
                + " item_count, media_count, manifest_key, started_at, finished_at, expires_at,"
                + " failure_code FROM backup_snapshots";
    }

    private Snapshot mapSnapshot(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Snapshot(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8), rs.getLong(9),
                rs.getString(10), instant(rs.getTimestamp(11)), instant(rs.getTimestamp(12)),
                instant(rs.getTimestamp(13)), rs.getString(14));
    }

    public void updateProgress(String snapshotId, String coverageJson, String cursorsJson) {
        jdbc.update("UPDATE backup_snapshots SET coverage_json = ?, cursors_json = ? WHERE id = ?",
                coverageJson, cursorsJson, snapshotId);
    }

    public void finishSnapshot(String snapshotId, String status, String coverageJson,
                               long itemCount, long mediaCount, String manifestKey,
                               String manifestSha256, Instant finishedAt, Instant expiresAt,
                               Instant nextAttemptAt, String failureCode) {
        jdbc.update("UPDATE backup_snapshots SET status = ?, coverage_json = ?, item_count = ?,"
                        + " media_count = ?, manifest_key = ?, manifest_sha256 = ?, finished_at = ?,"
                        + " expires_at = ?, next_attempt_at = ?, failure_code = ? WHERE id = ?",
                status, coverageJson, itemCount, mediaCount, manifestKey, manifestSha256,
                ts(finishedAt), ts(expiresAt), ts(nextAttemptAt), failureCode, snapshotId);
    }

    /** @return true when inserted, false when the item was already captured (resume). */
    public boolean insertItem(String snapshotId, long storeId, StoredItem item) {
        try {
            jdbc.update("INSERT INTO backup_snapshot_items (snapshot_id, store_id, entity, external_id,"
                            + " revision, url, fields_json, links_json, media_sha256, media_filename)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    snapshotId, storeId, item.entity(), item.externalId(), item.revision(), item.url(),
                    item.fieldsJson(), item.linksJson(), item.mediaSha256(), item.mediaFilename());
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    public List<StoredItem> items(String snapshotId) {
        return jdbc.query("SELECT entity, external_id, revision, url, fields_json, links_json,"
                        + " media_sha256, media_filename FROM backup_snapshot_items"
                        + " WHERE snapshot_id = ? ORDER BY entity, external_id",
                (rs, row) -> new StoredItem(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8)), snapshotId);
    }

    public long itemCount(String snapshotId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM backup_snapshot_items WHERE snapshot_id = ?", Long.class, snapshotId);
        return count == null ? 0 : count;
    }

    // ---- media dedup index ----

    /** @return true when this hash is new for the store (object must be uploaded). */
    public boolean registerMedia(long storeId, String sha256, String objectKey, long sizeBytes,
                                 String contentType, Instant now) {
        try {
            jdbc.update("INSERT INTO backup_media_objects (store_id, sha256, object_key, size_bytes,"
                            + " content_type, first_seen_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    storeId, sha256, objectKey, sizeBytes, contentType, ts(now), ts(now));
            return true;
        } catch (DuplicateKeyException duplicate) {
            jdbc.update("UPDATE backup_media_objects SET last_seen_at = ?"
                    + " WHERE store_id = ? AND sha256 = ?", ts(now), storeId, sha256);
            return false;
        }
    }

    public Optional<String> mediaKey(long storeId, String sha256) {
        return jdbc.query("SELECT object_key FROM backup_media_objects WHERE store_id = ? AND sha256 = ?",
                (rs, row) -> rs.getString(1), storeId, sha256).stream().findFirst();
    }

    // ---- audit ----

    public void audit(long storeId, String event, String snapshotId, String detailCode,
                      Long itemCount, Instant now) {
        jdbc.update("INSERT INTO backup_audit_events (store_id, event, snapshot_id, detail_code,"
                        + " item_count, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                storeId, event, snapshotId, detailCode, itemCount, ts(now));
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
