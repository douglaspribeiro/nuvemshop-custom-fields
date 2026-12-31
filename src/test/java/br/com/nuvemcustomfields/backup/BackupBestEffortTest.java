package br.com.nuvemcustomfields.backup;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;
import static org.junit.jupiter.api.Assertions.*;

/** Best-effort write mode: no recorded acceptance, no write. Ever. */
class BackupBestEffortTest {

    private static final Installation INSTALLATION =
            new Installation("nuvemshop", "nuvemcustomfields", "42", "current", "BR");
    private static final Ref PRODUCT = new Ref(Entity.PRODUCT, "p1");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC);

    private static Item product(String name) {
        return new Item(PRODUCT, "2026-12-30T00:00:00Z#abc", URI.create("https://loja.example/p1"),
                Map.of("name.pt", name, "handle.pt", "bolsa"), Map.of(), null);
    }

    private static BackupCapture.Manifest manifest() {
        Map<Entity, BackupCapture.Coverage> coverage = new EnumMap<>(Entity.class);
        for (Entity entity : Entity.values()) {
            coverage.put(entity, entity == Entity.CATEGORY_IMAGE || entity == Entity.NATIVE_FIELD
                    ? BackupCapture.Coverage.UNSUPPORTED : BackupCapture.Coverage.COMPLETE);
        }
        return new BackupCapture.Manifest(INSTALLATION, "snap-1", CLOCK.instant(),
                Map.of(PRODUCT, new BackupCapture.Entry(product("Bolsa"), null)), coverage);
    }

    private static BestEffortAcceptance acceptance(Installation installation) {
        return new BestEffortAcceptance(installation, "store-session:42",
                CLOCK.instant(), "bal01-best-effort-v1");
    }

    /** Platform without CAS: write re-inspects and rejects when the target moved. */
    private static final class BestEffortPlatform implements BackupPlatform {
        Item current = product("Bolsa alterada");
        int writes;

        @Override public Installation installation() { return INSTALLATION; }
        @Override public boolean active() { return true; }
        @Override public Capability capability(Entity entity, Action action) {
            return new Capability(true, action == Action.READ ? WriteMode.NONE : WriteMode.BEST_EFFORT,
                    Set.of("name.pt", "handle.pt"), Set.of(), false);
        }
        @Override public Page readPage(Entity entity, String cursor) { return new Page(List.of(), null); }
        @Override public Target inspect(Item desired) {
            return new Target(current, new Guard(Map.of(), Set.of()));
        }
        @Override public WriteResult write(Mutation mutation) {
            if (!inspect(mutation.desired()).equals(mutation.expected())) {
                return new WriteResult(Outcome.REJECTED, null, null);
            }
            writes++;
            current = mutation.desired();
            return new WriteResult(Outcome.APPLIED, PRODUCT, null);
        }
        @Override public Reconciliation reconcile(Mutation mutation) {
            return new Reconciliation(Effect.UNKNOWN, null);
        }
        @Override public Optional<Item> read(Ref ref) { return Optional.ofNullable(current); }
    }

    @Test
    void bestEffortWithoutAcceptanceNeverBecomesReady() {
        var platform = new BestEffortPlatform();
        var preview = new BackupRestore(manifest(), CLOCK).preview(platform, "op-1", PRODUCT);
        assertEquals(BackupRestore.Status.COVERAGE_UNAVAILABLE, preview.status());
        assertEquals(0, platform.writes);
    }

    @Test
    void acceptanceForAnotherInstallationIsIgnored() {
        var platform = new BestEffortPlatform();
        var other = new Installation("nuvemshop", "nuvemcustomfields", "99", "current", "BR");
        var preview = new BackupRestore(manifest(), CLOCK, acceptance(other))
                .preview(platform, "op-1", PRODUCT);
        assertEquals(BackupRestore.Status.COVERAGE_UNAVAILABLE, preview.status());
    }

    @Test
    void bestEffortWithAcceptanceIsReadyBestEffortAndCompletes() {
        var platform = new BestEffortPlatform();
        var restore = new BackupRestore(manifest(), CLOCK, acceptance(INSTALLATION));
        var preview = restore.preview(platform, "op-1", PRODUCT);
        assertEquals(BackupRestore.Status.READY_BEST_EFFORT, preview.status());
        var result = restore.confirm(platform, preview);
        assertEquals(BackupRestore.Status.COMPLETE, result.status());
        assertEquals("Bolsa", result.observed().fields().get("name.pt"));
        assertEquals(1, platform.writes);
    }

    @Test
    void concurrentEditBetweenPreviewAndConfirmNeedsNewPreview() {
        var platform = new BestEffortPlatform();
        var restore = new BackupRestore(manifest(), CLOCK, acceptance(INSTALLATION));
        var preview = restore.preview(platform, "op-1", PRODUCT);
        platform.current = product("Editado por outra pessoa");
        var result = restore.confirm(platform, preview);
        assertEquals(BackupRestore.Status.NEEDS_PREVIEW, result.status());
        assertEquals(0, platform.writes);
        assertEquals("Editado por outra pessoa", platform.current.fields().get("name.pt"));
    }

    @Test
    void documentedContractIsBestEffortForWritesAndNoneForReads() {
        var write = NuvemshopBackupContract.PRODUCT.documentedCapability(
                Action.UPDATE, Set.of("write_products"));
        assertTrue(write.supported());
        assertEquals(WriteMode.BEST_EFFORT, write.writeMode());
        assertFalse(write.guardedWrite());
        var read = NuvemshopBackupContract.PRODUCT.documentedCapability(
                Action.READ, Set.of("read_products"));
        assertEquals(WriteMode.NONE, read.writeMode());
        var noScope = NuvemshopBackupContract.COUPON.documentedCapability(
                Action.UPDATE, Set.of("read_coupons"));
        assertFalse(noScope.supported());
        assertEquals(WriteMode.NONE, noScope.writeMode());
        assertFalse(NuvemshopBackupContract.CATEGORY_IMAGE.documentedCapability(
                Action.READ, Set.of("read_products")).supported());
        assertFalse(NuvemshopBackupContract.NATIVE_FIELD.documentedCapability(
                Action.READ, Set.of("read_products")).supported());
    }

    @Test
    void flagsAreIndependentAndFailClosedByDefault() {
        var defaults = new BackupProperties(null, null, null, null);
        assertFalse(defaults.capture().allows(42));
        assertFalse(defaults.restore().allows(42));
        assertFalse(defaults.storage().configured());
        assertFalse(defaults.export().configured());

        var captureOnly = new BackupProperties(
                new BackupProperties.Capture(true, Set.of(42L), null, 0, 0, null, null, 0),
                null, null, null);
        assertTrue(captureOnly.capture().allows(42));
        assertFalse(captureOnly.capture().allows(43));
        assertFalse(captureOnly.restore().allows(42));
    }

    @Test
    void rateLimiterPacesPerStore() {
        long[] now = {0L};
        var limiter = new BackupRateLimiter(2.0, () -> now[0]);
        assertEquals(Duration.ZERO, limiter.reserve(1));
        assertEquals(Duration.ZERO, limiter.reserve(1));
        assertTrue(limiter.reserve(1).toMillis() >= 400);
        // Another store has its own bucket.
        assertEquals(Duration.ZERO, limiter.reserve(2));
        now[0] += Duration.ofSeconds(1).toNanos();
        assertEquals(Duration.ZERO, limiter.reserve(1));
    }
}
