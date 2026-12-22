package br.com.nuvemcustomfields.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;
import static br.com.nuvemcustomfields.backup.BackupRestore.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class BackupContractTest {
    private static final Ref PARENT = new Ref(Entity.CATEGORY, "c1");
    private static final Ref CATEGORY = new Ref(Entity.CATEGORY, "c2");
    private static final Ref PRODUCT = new Ref(Entity.PRODUCT, "p1");
    private static final Ref IMAGE = new Ref(Entity.PRODUCT_IMAGE, "i1");
    private static final Ref VARIANT = new Ref(Entity.VARIANT, "v1");
    private static final Ref PAGE = new Ref(Entity.PAGE, "pg1");
    private static final Ref COUPON = new Ref(Entity.COUPON, "cp1");
    private static final Ref CATEGORY_IMAGE = new Ref(Entity.CATEGORY_IMAGE, "kc1");
    private static final Ref NATIVE = new Ref(Entity.NATIVE_FIELD, "f1");
    private static final Media PNG = new Media("s1.png",
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jX1sAAAAASUVORK5CYII=");

    private static Stream<Arguments> matrix() {
        return Stream.of("BR", "ES-MX").flatMap(market -> Stream.of(
                CATEGORY, PRODUCT, VARIANT, IMAGE, PAGE, COUPON).flatMap(ref ->
                Stream.of(Action.UPDATE, Action.RECREATE).map(action -> Arguments.of(market, ref, action))));
    }

    @ParameterizedTest
    @MethodSource("matrix")
    void capturesAndRestoresDocumentedEntities(String market, Ref ref, Action action) {
        Fixture api = new Fixture(market);
        var manifest = api.snapshot();
        Item original = api.items.get(ref);
        assertEquals(original, manifest.items().get(ref).item());
        assertEquals(2L, manifest.counts().get(Entity.CATEGORY).longValue());

        Item current = replace(original, ref, "changed", Map.of(), Map.of(), null);
        if (action == Action.UPDATE) {
            api.items.put(ref, current);
        } else {
            api.items.remove(ref);
        }
        BackupRestore restore = new BackupRestore(manifest, api.clock);
        var preview = restore.preview(api, "restore", ref);
        assertEquals(READY, preview.status());
        assertEquals(action, preview.action());
        assertEquals(action == Action.UPDATE ? current : null, preview.before());
        assertEquals(0, api.writes);

        var result = restore.confirm(api, preview);
        assertEquals(COMPLETE, result.status());
        assertEquals(original.fields(), result.observed().fields());
        assertEquals(original.links(), result.observed().links());
        assertEquals(original.media(), result.observed().media());
        if (action == Action.UPDATE) {
            assertEquals(ref, result.observed().ref());
            assertEquals(original.url(), result.observed().url());
        } else {
            assertNotEquals(ref, result.observed().ref());
            if (original.url() != null) {
                assertNotEquals(original.url(), result.observed().url());
            }
        }
        assertEquals(result, restore.confirm(api, preview));
        assertEquals(1, api.writes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "ES-MX"})
    void rebindsHierarchyMediaCouponAndAutomaticallyCreatedVariant(String market) {
        Fixture api = new Fixture(market);
        BackupRestore restore = new BackupRestore(api.snapshot(), api.clock);
        api.items.clear();
        assertEquals(WAITING_FOR_LINK, restore.preview(api, "variant", VARIANT).status());

        Map<Ref, Ref> mapped = new HashMap<>();
        for (Ref ref : List.of(PARENT, CATEGORY, PRODUCT, IMAGE, VARIANT, COUPON)) {
            var preview = restore.preview(api, ref.id(), ref);
            assertEquals(READY, preview.status(), ref.toString());
            if (ref.equals(VARIANT)) {
                assertEquals(Action.UPDATE, preview.action());
            }
            var result = restore.confirm(api, preview);
            assertEquals(COMPLETE, result.status());
            mapped.put(ref, result.observed().ref());
            result.observed().links().values().forEach(targets ->
                    targets.forEach(target -> assertTrue(mapped.containsValue(target))));
        }
        assertEquals(List.of(mapped.get(CATEGORY)), api.items.get(mapped.get(COUPON)).links().get("categories"));
        assertEquals(List.of(mapped.get(IMAGE)), api.items.get(mapped.get(VARIANT)).links().get("image"));
        assertEquals(1, api.items.keySet().stream().filter(ref -> ref.entity() == Entity.VARIANT).count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "ES-MX"})
    void reportsConditionalCoverageAndRefusesUndocumentedWrites(String market) {
        Fixture api = new Fixture(market);
        var manifest = api.snapshot();
        assertEquals(BackupCapture.Coverage.UNSUPPORTED, manifest.coverage().get(Entity.CATEGORY_IMAGE));
        assertEquals(BackupCapture.Coverage.UNSUPPORTED, manifest.coverage().get(Entity.NATIVE_FIELD));
        api.documentedOnly = true;
        var restore = new BackupRestore(manifest, api.clock);
        assertEquals(COVERAGE_UNAVAILABLE, restore.preview(api, "variant", VARIANT).status());
        assertFalse(NuvemshopBackupContract.PAGE.modeledFields().contains("published"));
        assertFalse(NuvemshopBackupContract.COUPON.modeledFields().contains("used"));
        assertEquals(0, api.writes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "ES-MX"})
    void resumesPartialCaptureAndAssociatesImageHash(String market) {
        Fixture api = new Fixture(market);
        api.failPage = true;
        var partial = api.capture.resume(api);
        assertFalse(partial.restorable());
        assertEquals(1L, partial.counts().get(Entity.CATEGORY).longValue());
        assertThrows(IllegalArgumentException.class,
                () -> new BackupRestore(partial, api.clock).preview(api, "partial", CATEGORY));
        api.failPage = false;
        var completed = api.capture.resume(api);
        assertTrue(completed.restorable());
        assertEquals(partial.startedAt(), completed.startedAt());
        assertEquals(2L, completed.counts().get(Entity.CATEGORY).longValue());
        assertEquals(64, completed.items().get(IMAGE).mediaSha256().length());
        assertFalse(new BackupCapture.Entry(completed.items().get(IMAGE).item(), "wrong").intact());
        assertSame(api.capture, api.captures.start(api, "s1", api.clock));
        assertEquals(completed, api.capture.resume(api));
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "ES-MX"})
    void checksCandidateCategoryMediaAndNativeFieldWhenAdapterSuppliesCoverage(String market) {
        Fixture api = new Fixture(market);
        api.extendedCoverage = true;
        var manifest = api.snapshot();
        assertEquals(BackupCapture.Coverage.COMPLETE, manifest.coverage().get(Entity.CATEGORY_IMAGE));
        assertEquals(BackupCapture.Coverage.COMPLETE, manifest.coverage().get(Entity.NATIVE_FIELD));
        assertEquals(PNG, manifest.items().get(CATEGORY_IMAGE).item().media());
        var restore = new BackupRestore(manifest, api.clock);
        api.items.remove(CATEGORY);
        api.items.remove(CATEGORY_IMAGE);
        var category = restore.confirm(api, restore.preview(api, "recreate-category", CATEGORY)).observed().ref();
        var photo = restore.confirm(api, restore.preview(api, "recreate-category-photo", CATEGORY_IMAGE));
        assertEquals(COMPLETE, photo.status());
        assertEquals(List.of(category), photo.observed().links().get("category"));
        api.items.remove(PRODUCT);
        var product = restore.confirm(api, restore.preview(api, "recreate-product", PRODUCT)).observed().ref();
        var field = restore.confirm(api, restore.preview(api, "restore-field", NATIVE));
        assertEquals(COMPLETE, field.status());
        assertEquals(List.of(product), field.observed().links().get("owner"));
        assertEquals(market.equals("BR") ? "algodão" : "algodón", field.observed().fields().get("value"));
    }

    @Test
    void recordsMissingFileAsPartialAndRefusesRestoreOfThatImage() {
        Fixture api = new Fixture("BR");
        Item photo = api.items.get(IMAGE);
        api.items.put(IMAGE, replace(photo, IMAGE, photo.revision(), photo.fields(), photo.links(), null));
        var manifest = api.snapshot();
        assertTrue(manifest.restorable());
        assertEquals(BackupCapture.Coverage.PARTIAL, manifest.coverage().get(Entity.PRODUCT_IMAGE));
        var restore = new BackupRestore(manifest, api.clock);
        assertEquals(COVERAGE_UNAVAILABLE, restore.preview(api, "restore-photo", IMAGE).status());
        assertEquals(0, api.writes);
    }

    @Test
    void isolatesMarketStoreAppGenerationAndPlatformEvenForTheSameExternalId() {
        Fixture a = new Fixture("BR");
        var manifest = a.snapshot();
        var restore = new BackupRestore(manifest, a.clock);
        var preview = restore.preview(a, "write", VARIANT);
        for (Installation installation : List.of(
                new Installation("shopify", "backup", "1", "first", "BR"),
                new Installation("nuvemshop", "other-app", "1", "first", "BR"),
                new Installation("nuvemshop", "backup", "2", "first", "BR"),
                new Installation("nuvemshop", "backup", "1", "second", "BR"),
                new Installation("nuvemshop", "backup", "1", "first", "ES-MX"))) {
            Fixture other = new Fixture("BR");
            other.installation = installation;
            assertNotSame(a.capture, a.captures.start(other, "s1", other.clock));
            assertThrows(IllegalArgumentException.class, () -> a.capture.resume(other));
            assertThrows(IllegalArgumentException.class, () -> restore.preview(other, "write", VARIANT));
            assertThrows(IllegalArgumentException.class, () -> restore.confirm(other, preview));
            assertEquals(0, other.writes);
        }
        Fixture shopify = new Fixture("BR");
        shopify.installation = new Installation("shopify", "backup", "gid://shopify/Shop/1", "first", "BR");
        Item product = shopify.items.remove(PRODUCT);
        Ref opaque = new Ref(Entity.PRODUCT, "gid://shopify/Product/1");
        shopify.items.put(opaque, replace(product, opaque, "1", product.fields(), Map.of(), null));
        assertTrue(shopify.captures.start(shopify, "s1", shopify.clock).resume(shopify).items().containsKey(opaque));
        a.active = false;
        assertThrows(IllegalArgumentException.class, () -> restore.confirm(a, preview));
        assertEquals(0, a.writes);
    }

    enum ChangeTiming { BEFORE_CONFIRMATION, INSIDE_WRITE }

    private static Stream<Arguments> raceMatrix() {
        return Stream.of("BR", "ES-MX").flatMap(market -> Stream.of(ChangeTiming.values())
                .map(timing -> Arguments.of(market, timing)));
    }

    private static Stream<Arguments> collisionMatrix() {
        return raceMatrix().flatMap(row -> Stream.of(CATEGORY, PRODUCT, PAGE, VARIANT, COUPON)
                .map(ref -> Arguments.of(row.get()[0], row.get()[1], ref)));
    }

    @ParameterizedTest
    @MethodSource("raceMatrix")
    void preventsStaleTargetWrites(String market, ChangeTiming timing) {
        Fixture api = new Fixture(market);
        BackupRestore restore = new BackupRestore(api.snapshot(), api.clock);
        var preview = restore.preview(api, "variant", VARIANT);
        assertEquals(READY, preview.status());

        Item item = api.items.get(VARIANT);
        Item changed = replace(item, VARIANT, "other-write", Map.of("stock", "99"), item.links(), null);
        api.change(timing, () -> api.items.put(VARIANT, changed));
        assertEquals(NEEDS_PREVIEW, restore.confirm(api, preview).status());
        assertEquals(changed, api.items.get(VARIANT));
        assertNoWrite(api, timing);
    }

    @ParameterizedTest
    @MethodSource("raceMatrix")
    void preventsProductRecreationWhenLinkedCategoryChangesUnderTheSameId(String market, ChangeTiming timing) {
        Fixture api = new Fixture(market);
        BackupRestore restore = new BackupRestore(api.snapshot(), api.clock);
        api.items.remove(PRODUCT);
        var preview = restore.preview(api, "product", PRODUCT);
        assertEquals(READY, preview.status());
        assertEquals(Action.RECREATE, preview.action());

        Item category = api.items.get(CATEGORY);
        Item moved = replace(category, CATEGORY, "moved", category.fields(), Map.of(), null);
        api.change(timing, () -> api.items.put(CATEGORY, moved));
        assertEquals(NEEDS_PREVIEW, restore.confirm(api, preview).status());
        assertEquals(moved, api.items.get(CATEGORY));
        assertEquals(1, api.items.values().stream().filter(item -> item.ref().equals(CATEGORY)).count());
        assertFalse(api.items.keySet().stream().anyMatch(ref -> ref.entity() == Entity.PRODUCT));
        assertNoWrite(api, timing);

        var fresh = restore.preview(api, "product-fresh", PRODUCT);
        assertEquals(READY, fresh.status());
        var result = restore.confirm(api, fresh);
        assertEquals(COMPLETE, result.status());
        assertEquals(List.of(CATEGORY), result.observed().links().get("categories"));
    }

    @ParameterizedTest
    @MethodSource("collisionMatrix")
    void refusesNewNaturalKeyCollisionsWithoutChangingTheOtherItem(String market, ChangeTiming timing, Ref ref) {
        Fixture api = new Fixture(market);
        BackupRestore restore = new BackupRestore(api.snapshot(), api.clock);
        Item original = api.items.remove(ref);
        var preview = restore.preview(api, "recreate", ref);
        assertEquals(READY, preview.status());
        assertEquals(Action.RECREATE, preview.action());

        Ref foreignRef = new Ref(ref.entity(), "foreign");
        Item foreign = replace(original, foreignRef, "other-item", original.fields(), original.links(), null);
        api.change(timing, () -> api.items.put(foreignRef, foreign));
        assertEquals(NEEDS_PREVIEW, restore.confirm(api, preview).status());
        assertEquals(foreign, api.items.get(foreignRef));
        assertFalse(api.items.containsKey(ref));
        assertNoWrite(api, timing);
        assertEquals(CONFLICT, restore.preview(api, "new-preview", ref).status());
    }

    private static void assertNoWrite(Fixture api, ChangeTiming timing) {
        assertEquals(0, api.writes);
        assertEquals(timing == ChangeTiming.INSIDE_WRITE ? 1 : 0, api.writeCalls);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "ES-MX"})
    void honorsRetryAfterAndReconcilesLostCreateWithoutResending(String market) {
        Fixture api = new Fixture(market);
        BackupRestore restore = new BackupRestore(api.snapshot(), api.clock);
        api.items.remove(PAGE);
        var preview = restore.preview(api, "recover", PAGE);
        api.throttled = true;
        assertEquals(THROTTLED, restore.confirm(api, preview).status());
        assertEquals(THROTTLED, restore.confirm(api, preview).status());
        assertEquals(1, api.writeCalls);
        api.clock.now = api.clock.now.plusSeconds(9);
        assertEquals(THROTTLED, restore.confirm(api, preview).status());
        assertEquals(1, api.writeCalls);
        api.clock.now = api.clock.now.plusSeconds(1);
        api.loseResponse = true;
        assertEquals(UNCERTAIN, restore.confirm(api, preview).status());
        assertEquals(CONFLICT, restore.preview(api, "other-key", PAGE).status());
        api.reconciliationAvailable = false;
        assertEquals(UNCERTAIN, restore.confirm(api, preview).status());
        api.reconciliationAvailable = true;
        assertEquals(COMPLETE, restore.confirm(api, preview).status());
        assertEquals(1, api.writes);
        assertEquals(2, api.writeCalls);
    }

    @Test
    void recordsObservedMediaMismatchAsPartialAndKeepsDependentsBlocked() {
        Fixture api = new Fixture("BR");
        BackupRestore restore = new BackupRestore(api.snapshot(), api.clock);
        var preview = restore.preview(api, "media", IMAGE);
        api.transformMedia = true;
        assertEquals(PARTIAL, restore.confirm(api, preview).status());
        assertEquals(WAITING_FOR_LINK, restore.preview(api, "variant", VARIANT).status());
        assertEquals(1, api.writes);
    }

    @Test
    void documentedRoutesAndScopesDoNotPromiseGuardOrUnprovenOperations() {
        assertEquals(new NuvemshopBackupContract.Route("PUT", "/products/{product_id}/variants/{id}"),
                NuvemshopBackupContract.VARIANT.route(Action.UPDATE).orElseThrow());
        assertEquals("read_content", NuvemshopBackupContract.PAGE.candidateScope(Action.READ).orElseThrow());
        assertEquals("write_coupons", NuvemshopBackupContract.COUPON.candidateScope(Action.RECREATE).orElseThrow());
        assertFalse(NuvemshopBackupContract.COUPON.documentedCapability(Action.UPDATE, Set.of("read_coupons")).supported());
        assertFalse(NuvemshopBackupContract.PRODUCT_IMAGE.documentedCapability(Action.UPDATE, Set.of("write_products")).guardedWrite());
        assertTrue(NuvemshopBackupContract.CATEGORY_IMAGE.route(Action.RECREATE).isEmpty());
        assertTrue(NuvemshopBackupContract.NATIVE_FIELD.route(Action.UPDATE).isEmpty());
    }

    private static Item replace(Item source, Ref ref, String revision, Map<String, String> fields,
                                Map<String, List<Ref>> links, Media media) {
        return new Item(ref, revision, source.url(), fields, links, media);
    }

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-01T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }

    private static final class Fixture implements BackupPlatform {
        final MutableClock clock = new MutableClock();
        final Map<Ref, Item> items = new LinkedHashMap<>();
        final Map<Ref, Ref> automaticallyCreated = new HashMap<>();
        final BackupCapture captures = new BackupCapture();
        final BackupCapture.Capture capture;
        Installation installation;
        boolean active = true;
        boolean documentedOnly;
        boolean extendedCoverage;
        boolean failPage;
        boolean throttled;
        boolean loseResponse;
        Runnable concurrentChange;
        boolean transformMedia;
        boolean reconciliationAvailable = true;
        Ref uncertain;
        int writes;
        int writeCalls;

        Fixture(String market) {
            boolean br = market.equals("BR");
            installation = new Installation("nuvemshop", "backup", "1", "first", market);
            capture = captures.start(this, "s1", clock);
            put(PARENT, Map.of("name", br ? "Acessórios" : "Accesorios", "handle", "bal"), Map.of(), null);
            put(CATEGORY, Map.of("name", br ? "Bolsas" : "Bolsos", "handle", "bal-bolsas"),
                    Map.of("parent", List.of(PARENT)), null);
            put(PRODUCT, Map.of("name", br ? "Bolsa QA" : "Bolso QA", "handle", "bal-qa",
                    "description", "S1 QA", "published", "true"), Map.of("categories", List.of(CATEGORY)), null);
            put(IMAGE, Map.of("position", "2", "alt", "S1"), Map.of("product", List.of(PRODUCT)), PNG);
            put(VARIANT, Map.of("sku", "BAL", "values", br ? "Azul BR" : "Azul MX",
                    "price", "120.00", "stock", "3"), Map.of("product", List.of(PRODUCT), "image", List.of(IMAGE)), null);
            put(PAGE, Map.of("name", br ? "Cuidados" : "Cuidado", "content", "<p>S1</p>",
                    "handle", "bal-cuidados"), Map.of(), null);
            put(COUPON, Map.of("code", "BALQA10", "type", "percentage", "value", "10", "max_uses", "5",
                    "start_date", "2027-01-01", "end_date", "2027-01-07"), Map.of("categories", List.of(CATEGORY)), null);
            put(CATEGORY_IMAGE, Map.of(), Map.of("category", List.of(CATEGORY)), PNG);
            put(NATIVE, Map.of("value", br ? "algodão" : "algodón"), Map.of("owner", List.of(PRODUCT)), null);
        }

        void put(Ref ref, Map<String, String> fields, Map<String, List<Ref>> links, Media media) {
            URI url = switch (ref.entity()) {
                case PAGE, PRODUCT, CATEGORY, PRODUCT_IMAGE -> URI.create("https://fixture.invalid/" + ref.id());
                default -> null;
            };
            items.put(ref, new Item(ref, "1", url, fields, links, media));
        }

        BackupCapture.Manifest snapshot() { return capture.resume(this); }
        @Override public Installation installation() { return installation; }
        @Override public boolean active() { return active; }

        @Override
        public Capability capability(Entity entity, Action action) {
            if (extendedCoverage && entity == Entity.CATEGORY_IMAGE) {
                return new Capability(true, true, Set.of(), Set.of("category"), true);
            }
            if (extendedCoverage && entity == Entity.NATIVE_FIELD) {
                return new Capability(true, true, Set.of("value"), Set.of("owner"), false);
            }
            var contract = NuvemshopBackupContract.forEntity(entity);
            var documented = contract.documentedCapability(action, contract.candidateScope(action).stream()
                    .collect(java.util.stream.Collectors.toSet()));
            return new Capability(documented.supported(), documented.supported() && !documentedOnly,
                    documented.fields(), documented.links(), documented.media());
        }

        @Override
        public Page readPage(Entity entity, String cursor) {
            List<Item> rows = items.values().stream().filter(item -> item.ref().entity() == entity).toList();
            if (rows.size() > 1) {
                if (cursor == null) {
                    return new Page(rows.subList(0, 1), "next");
                }
                if (failPage) {
                    throw new IllegalStateException("Simulated page failure");
                }
                return new Page(rows.subList(1, rows.size()), null);
            }
            return new Page(rows, null);
        }

        void change(ChangeTiming timing, Runnable change) {
            if (timing == ChangeTiming.BEFORE_CONFIRMATION) {
                change.run();
            } else {
                concurrentChange = change;
            }
        }

        @Override
        public synchronized Target inspect(Item desired) {
            Ref destination = automaticallyCreated.getOrDefault(desired.ref(), desired.ref());
            Item existing = items.get(destination);
            Map<Ref, String> linkRevisions = new HashMap<>();
            for (List<Ref> refs : desired.links().values()) {
                for (Ref ref : refs) {
                    Item link = items.get(ref);
                    if (link == null || link.revision() == null) {
                        return new Target(existing, null);
                    }
                    linkRevisions.put(ref, link.revision());
                }
            }

            Set<Ref> conflicts = new HashSet<>();
            Optional<String> key = naturalKey(desired);
            if (key.isPresent()) {
                for (Item candidate : items.values()) {
                    if (candidate.ref().entity() == destination.entity() && !candidate.ref().equals(destination)
                            && key.equals(naturalKey(candidate))) {
                        conflicts.add(candidate.ref());
                    }
                }
            }
            return new Target(existing, new Guard(linkRevisions, conflicts));
        }

        private Optional<String> naturalKey(Item item) {
            String key = switch (item.ref().entity()) {
                case PRODUCT, CATEGORY, PAGE -> item.fields().get("handle");
                case COUPON -> item.fields().get("code");
                case VARIANT -> item.fields().get("sku");
                default -> null;
            };
            return Optional.ofNullable(key).filter(value -> !value.isBlank())
                    .map(value -> value.toLowerCase(Locale.ROOT));
        }

        @Override
        public synchronized WriteResult write(Mutation mutation) {
            writeCalls++;
            if (concurrentChange != null) {
                Runnable change = concurrentChange;
                concurrentChange = null;
                change.run();
            }
            Target current = inspect(mutation.desired());
            if (!current.equals(mutation.expected())) {
                return new WriteResult(Outcome.REJECTED, null, null);
            }
            if (throttled) {
                throttled = false;
                return new WriteResult(Outcome.THROTTLED, null, Duration.ofSeconds(10));
            }
            writes++;
            Item desired = mutation.desired();
            Ref ref = mutation.action() == Action.UPDATE ? mutation.expected().existing().ref()
                    : new Ref(desired.ref().entity(), desired.ref().id() + "-new");
            put(ref, desired.fields(), desired.links(), transformMedia ? new Media("output.png", "eA==") : desired.media());
            if (mutation.action() == Action.RECREATE && ref.entity() == Entity.PRODUCT) {
                Ref automatic = new Ref(Entity.VARIANT, "automatic");
                put(automatic, Map.of("stock", "0"), Map.of("product", List.of(ref)), null);
                automaticallyCreated.put(VARIANT, automatic);
            }
            if (loseResponse) {
                uncertain = ref;
                throw new IllegalStateException("Simulated timeout after write");
            }
            return new WriteResult(Outcome.APPLIED, ref, null);
        }

        @Override
        public Reconciliation reconcile(Mutation mutation) {
            return reconciliationAvailable && uncertain != null ? new Reconciliation(Effect.APPLIED, uncertain)
                    : new Reconciliation(Effect.UNKNOWN, null);
        }

        @Override
        public Optional<Item> read(Ref ref) { return Optional.ofNullable(items.get(ref)); }
    }
}
