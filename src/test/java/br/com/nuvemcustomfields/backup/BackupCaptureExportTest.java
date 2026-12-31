package br.com.nuvemcustomfields.backup;

import br.com.nuvemcustomfields.entity.Store;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipInputStream;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end offline: capture (fake platform) -> JDBC + memory bucket with dedup ->
 * encrypted export -> decrypt -> ZIP contents. H2 stands in for MySQL; the migration
 * itself is MySQL DDL and is not executed here.
 */
class BackupCaptureExportTest {

    private static final long STORE_ID = 42L;
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();

    private JdbcTemplate jdbc;
    private BackupSnapshotStore store;
    private BackupObjectStorages storage;
    private BackupProperties properties;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:bal01-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE backup_store_settings (store_id BIGINT PRIMARY KEY,"
                + " capture_enabled BOOLEAN NOT NULL DEFAULT FALSE, interval_hours INT NOT NULL DEFAULT 24,"
                + " retention_days INT NOT NULL DEFAULT 30, next_capture_at TIMESTAMP NULL,"
                + " last_complete_at TIMESTAMP NULL, lease_owner VARCHAR(64) NULL,"
                + " lease_expires_at TIMESTAMP NULL, created_at TIMESTAMP NOT NULL,"
                + " updated_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE backup_best_effort_acceptances (id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + " store_id BIGINT NOT NULL, accepted_by VARCHAR(128) NOT NULL,"
                + " terms_version VARCHAR(64) NOT NULL, source VARCHAR(32) NOT NULL,"
                + " accepted_at TIMESTAMP NOT NULL, revoked_at TIMESTAMP NULL)");
        jdbc.execute("CREATE TABLE backup_snapshots (id VARCHAR(36) PRIMARY KEY, store_id BIGINT NOT NULL,"
                + " source_store_id BIGINT NOT NULL, target_store_id BIGINT NULL,"
                + " mode VARCHAR(24) NOT NULL DEFAULT 'SAME_STORE', trigger_kind VARCHAR(24) NOT NULL,"
                + " slot_key VARCHAR(128) NOT NULL, status VARCHAR(24) NOT NULL, coverage_json TEXT NULL,"
                + " cursors_json TEXT NULL, item_count BIGINT NOT NULL DEFAULT 0,"
                + " media_count BIGINT NOT NULL DEFAULT 0, manifest_key VARCHAR(512) NULL,"
                + " manifest_sha256 CHAR(64) NULL, schema_version INT NOT NULL DEFAULT 1,"
                + " currency CHAR(3) NULL, locale VARCHAR(16) NULL, started_at TIMESTAMP NOT NULL,"
                + " finished_at TIMESTAMP NULL, expires_at TIMESTAMP NULL,"
                + " next_attempt_at TIMESTAMP NULL, failure_code VARCHAR(64) NULL,"
                + " UNIQUE (store_id, slot_key))");
        jdbc.execute("CREATE TABLE backup_snapshot_items (snapshot_id VARCHAR(36) NOT NULL,"
                + " store_id BIGINT NOT NULL, entity VARCHAR(32) NOT NULL, external_id VARCHAR(128) NOT NULL,"
                + " revision VARCHAR(256) NULL, url VARCHAR(1024) NULL, fields_json TEXT NOT NULL,"
                + " links_json TEXT NOT NULL, media_sha256 CHAR(64) NULL, media_filename VARCHAR(255) NULL,"
                + " PRIMARY KEY (snapshot_id, entity, external_id))");
        jdbc.execute("CREATE TABLE backup_media_objects (store_id BIGINT NOT NULL, sha256 CHAR(64) NOT NULL,"
                + " object_key VARCHAR(512) NOT NULL, size_bytes BIGINT NOT NULL,"
                + " content_type VARCHAR(128) NULL, first_seen_at TIMESTAMP NOT NULL,"
                + " last_seen_at TIMESTAMP NOT NULL, PRIMARY KEY (store_id, sha256))");
        jdbc.execute("CREATE TABLE backup_audit_events (id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + " store_id BIGINT NOT NULL, event VARCHAR(48) NOT NULL, snapshot_id VARCHAR(36) NULL,"
                + " detail_code VARCHAR(64) NULL, item_count BIGINT NULL, created_at TIMESTAMP NOT NULL)");
        store = new BackupSnapshotStore(jdbc);
        properties = new BackupProperties(
                new BackupProperties.Capture(true, Set.of(STORE_ID), null, 0, 0, null, null, 0),
                new BackupProperties.Restore(false, Set.of(), null),
                new BackupProperties.Storage(BackupProperties.StorageProvider.MEMORY,
                        "", "backup", null, "", null, null, null, 0),
                new BackupProperties.Export("test-signing-key-with-32-plus-chars!!", 0, 10_000));
        storage = new BackupObjectStorages(properties);
        store.saveSettings(STORE_ID, true, 24, 30, CLOCK.instant(), CLOCK.instant());
    }

    private Store merchant() {
        Store merchant = new Store();
        merchant.setStoreId(STORE_ID);
        merchant.setStoreCountryCode("BR");
        merchant.setStoreCurrency("BRL");
        merchant.setAccessToken("token-de-teste");
        return merchant;
    }

    /** Fake platform: 2 images sharing the same bytes (dedup), no category-image route. */
    private BackupPlatform fakePlatform(boolean throttleCoupons) {
        Media png = new Media("foto.png",
                Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4}));
        Map<Entity, List<Item>> data = Map.of(
                Entity.CATEGORY, List.of(new Item(new Ref(Entity.CATEGORY, "1"), "r1", null,
                        Map.of("name.pt", "Bolsas"), Map.of(), null)),
                Entity.PRODUCT, List.of(new Item(new Ref(Entity.PRODUCT, "10"), "r2", null,
                        Map.of("name.pt", "Bolsa QA"),
                        Map.of("categories", List.of(new Ref(Entity.CATEGORY, "1"))), null)),
                Entity.VARIANT, List.of(new Item(new Ref(Entity.VARIANT, "100"), "r3", null,
                        Map.of("sku", "BAL-1"),
                        Map.of("product", List.of(new Ref(Entity.PRODUCT, "10"))), null)),
                Entity.PRODUCT_IMAGE, List.of(
                        new Item(new Ref(Entity.PRODUCT_IMAGE, "1000"), "r4", null,
                                Map.of("position", "1"),
                                Map.of("product", List.of(new Ref(Entity.PRODUCT, "10"))), png),
                        new Item(new Ref(Entity.PRODUCT_IMAGE, "1001"), "r5", null,
                                Map.of("position", "2"),
                                Map.of("product", List.of(new Ref(Entity.PRODUCT, "10"))), png)),
                Entity.PAGE, List.of(new Item(new Ref(Entity.PAGE, "20"), "r6", null,
                        Map.of("name.pt", "Cuidados"), Map.of(), null)),
                Entity.COUPON, List.of(new Item(new Ref(Entity.COUPON, "30"), "r7", null,
                        Map.of("code", "BALQA10"), Map.of(), null)));
        return new BackupPlatform() {
            @Override public Installation installation() {
                return new Installation("nuvemshop", "nuvemcustomfields", "42", "current", "BR");
            }
            @Override public boolean active() { return true; }
            @Override public Capability capability(Entity entity, Action action) {
                boolean supported = data.containsKey(entity);
                return new Capability(supported, WriteMode.NONE,
                        Set.of("name.pt", "sku", "position", "code"),
                        Set.of("categories", "product"), entity == Entity.PRODUCT_IMAGE);
            }
            @Override public Page readPage(Entity entity, String cursor) {
                if (throttleCoupons && entity == Entity.COUPON) {
                    throw new NuvemshopBackupPlatform.Throttled(Duration.ofMinutes(5));
                }
                return new Page(data.getOrDefault(entity, List.of()), null);
            }
            @Override public Target inspect(Item desired) { return new Target(null, null); }
            @Override public WriteResult write(Mutation mutation) {
                return new WriteResult(Outcome.REJECTED, null, null);
            }
            @Override public Reconciliation reconcile(Mutation mutation) {
                return new Reconciliation(Effect.UNKNOWN, null);
            }
            @Override public Optional<Item> read(Ref ref) { return Optional.empty(); }
        };
    }

    private BackupCaptureService captureService() {
        return new BackupCaptureService(properties, store, storage, null, null, JSON, CLOCK);
    }

    @Test
    void capturePersistsItemsDedupsMediaAndWritesManifest() {
        var result = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(false),
                "MANUAL", "slot-1");
        // PARTIAL is honest: category image + native field have no route.
        assertEquals(BackupCaptureService.Outcome.PARTIAL, result.outcome());
        assertEquals(7, result.itemCount());
        assertEquals(BackupCapture.Coverage.UNSUPPORTED,
                result.coverage().get(Entity.CATEGORY_IMAGE));
        assertEquals(BackupCapture.Coverage.COMPLETE, result.coverage().get(Entity.PRODUCT));

        Long mediaRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM backup_media_objects WHERE store_id = ?", Long.class, STORE_ID);
        assertEquals(1L, mediaRows); // two images, same bytes, stored once
        var snapshot = store.snapshot(STORE_ID, result.snapshotId()).orElseThrow();
        assertTrue(snapshot.restorable());
        assertNotNull(snapshot.manifestKey());
        assertTrue(storage.exists(snapshot.manifestKey()));

        // Same slot again: idempotent, no second snapshot.
        var again = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(false),
                "MANUAL", "slot-1");
        assertEquals(result.snapshotId(), again.snapshotId());
        assertEquals(1, store.snapshots(STORE_ID, 10).size());
    }

    @Test
    void throttledCaptureStaysResumableAndResumesSameSnapshot() {
        var throttled = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(true),
                "SCHEDULED", "slot-throttle");
        assertEquals(BackupCaptureService.Outcome.THROTTLED, throttled.outcome());
        assertNotNull(throttled.retryAt());
        var snapshot = store.snapshot(STORE_ID, throttled.snapshotId()).orElseThrow();
        assertEquals("RUNNING", snapshot.status());
        assertFalse(snapshot.restorable());

        var resumed = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(false),
                "SCHEDULED", "slot-throttle");
        assertEquals(throttled.snapshotId(), resumed.snapshotId());
        assertEquals(BackupCaptureService.Outcome.PARTIAL, resumed.outcome());
        assertEquals(7, resumed.itemCount()); // no duplicates from the first attempt
    }

    @Test
    void leaseBlocksConcurrentCaptureForSameStore() {
        assertTrue(store.claimLease(STORE_ID, "other-owner", CLOCK.instant(),
                CLOCK.instant().plus(Duration.ofMinutes(30))));
        var result = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(false),
                "MANUAL", "slot-lease");
        assertEquals(BackupCaptureService.Outcome.SKIPPED_LEASED, result.outcome());
    }

    @Test
    void acceptanceIsRecordedAndQueryable() {
        assertTrue(store.currentAcceptance(STORE_ID, "bal01-best-effort-v1").isEmpty());
        store.recordAcceptance(STORE_ID, "store-session:42", "bal01-best-effort-v1",
                "MERCHANT_SESSION", CLOCK.instant());
        assertTrue(store.currentAcceptance(STORE_ID, "bal01-best-effort-v1").isPresent());
        assertTrue(store.currentAcceptance(STORE_ID, "other-terms").isEmpty());
    }

    @Test
    void encryptedExportRoundTripsAndRejectsWrongPassword() throws Exception {
        var result = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(false),
                "MANUAL", "slot-export");
        var exportService = new BackupExportService(properties, store, storage, JSON, CLOCK);
        char[] password = "senha-do-lojista-123".toCharArray();
        var exported = exportService.export(STORE_ID, result.snapshotId(), password);
        assertTrue(exported.filename().endsWith(".ncfbackup"));
        String head = new String(exported.encryptedBytes(), 0, 8, StandardCharsets.UTF_8);
        assertTrue(head.startsWith("NCFBKP1"));
        assertFalse(new String(exported.encryptedBytes(), StandardCharsets.UTF_8)
                .contains("BALQA10")); // coupon code never in clear text

        byte[] zip = BackupExportCrypto.decrypt(exported.encryptedBytes(), password);
        List<String> entries = new ArrayList<>();
        String items = null;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                entries.add(entry.getName());
                if (entry.getName().equals("items.jsonl")) {
                    items = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        assertTrue(entries.containsAll(List.of(
                "manifest.json", "items.jsonl", "LEIA-ME.txt", "signature.json")));
        assertEquals(1, entries.stream().filter(name -> name.startsWith("media/")).count());
        assertNotNull(items);
        assertTrue(items.contains("Bolsa QA"));

        assertThrows(IllegalArgumentException.class, () -> BackupExportCrypto.decrypt(
                exported.encryptedBytes(), "senha-errada-12345".toCharArray()));
        byte[] tampered = exported.encryptedBytes().clone();
        tampered[tampered.length - 1] ^= 1;
        assertThrows(IllegalArgumentException.class,
                () -> BackupExportCrypto.decrypt(tampered, password));
        assertThrows(IllegalArgumentException.class,
                () -> exportService.export(STORE_ID, result.snapshotId(), "curta".toCharArray()));
        // Another store cannot export this snapshot (IDOR).
        assertThrows(IllegalArgumentException.class,
                () -> exportService.export(99L, result.snapshotId(), password));
    }

    @Test
    void exportRefusesWithoutSigningKey() {
        var noKey = new BackupProperties(properties.capture(), properties.restore(),
                properties.storage(), new BackupProperties.Export("", 0, 10_000));
        var result = captureService().captureWithPlatform(merchant(),
                store.settings(STORE_ID).orElseThrow(), fakePlatform(false),
                "MANUAL", "slot-nokey");
        var exportService = new BackupExportService(noKey, store, storage, JSON, CLOCK);
        assertThrows(IllegalStateException.class, () -> exportService.export(
                STORE_ID, result.snapshotId(), "senha-do-lojista-123".toCharArray()));
    }
}
