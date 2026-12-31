package br.com.nuvemcustomfields.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;
import static org.junit.jupiter.api.Assertions.*;

/** Capture parsing against a fake transport: no network, no real store. */
class NuvemshopBackupPlatformTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Installation INSTALLATION =
            new Installation("nuvemshop", "nuvemcustomfields", "42", "current", "BR");
    private static final Set<String> SCOPES = Set.of(
            "read_products", "read_content", "read_coupons");

    private static JsonNode node(String text) {
        try {
            return JSON.readTree(text);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static final class FakeTransport implements NuvemshopBackupPlatform.Transport {
        final Map<String, String> pages = new java.util.HashMap<>();
        final List<String> requested = new ArrayList<>();
        boolean throttleNext;

        @Override
        public Response get(String path, int page, int perPage) {
            requested.add(path + "?page=" + page);
            if (throttleNext) {
                throttleNext = false;
                throw new NuvemshopBackupPlatform.Throttled(Duration.ofSeconds(30));
            }
            String key = path + "#" + page;
            String body = pages.get(key);
            if (body == null) return new Response(node("[]"), null);
            String next = pages.containsKey(path + "#" + (page + 1))
                    ? String.valueOf(page + 1) : null;
            return new Response(node(body), next);
        }

        @Override
        public byte[] getBytes(URI url, long maxBytes) {
            return new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        }
    }

    private NuvemshopBackupPlatform platform(FakeTransport transport, Set<String> scopes) {
        return new NuvemshopBackupPlatform(INSTALLATION, true, scopes, transport,
                200, 1024 * 1024, () -> { });
    }

    private FakeTransport catalog() {
        var transport = new FakeTransport();
        transport.pages.put("/categories#1", """
                [{"id":1,"name":{"pt":"Acessorios","es":"Accesorios"},"handle":{"pt":"acessorios"},
                  "parent":null,"updated_at":"2026-12-01T00:00:00Z","secret_field":"drop-me"},
                 {"id":2,"name":{"pt":"Bolsas"},"handle":{"pt":"bolsas"},"parent":1}]""");
        transport.pages.put("/products#1", """
                [{"id":10,"name":{"pt":"Bolsa QA","es":"Bolso QA"},"description":{"pt":"<p>x</p>"},
                  "handle":{"pt":"bolsa-qa"},"published":true,"categories":[{"id":2}],
                  "updated_at":"2026-12-02T00:00:00Z"}]""");
        transport.pages.put("/products/10/variants#1", """
                [{"id":100,"sku":"BAL-1","price":"120.00","stock":3,
                  "values":[{"pt":"Azul"}],"image_id":1000}]""");
        transport.pages.put("/products/10/images#1", """
                [{"id":1000,"position":1,"alt":{"pt":"frente"},
                  "src":"https://203.0.113.10/img/bolsa.png"}]""");
        transport.pages.put("/pages#1", """
                [{"id":20,"name":{"pt":"Cuidados"},"content":{"pt":"<p>c</p>"},
                  "handle":{"pt":"cuidados"}}]""");
        transport.pages.put("/coupons#1", """
                [{"id":30,"code":"BALQA10","type":"percentage","value":"10","max_uses":5,
                  "used":99,"categories":[{"id":2}],"products":[]}]""");
        return transport;
    }

    @Test
    void capturesSixRoutedEntitiesWithAllowlistAndLinks() {
        var platform = platform(catalog(), SCOPES);

        var categories = platform.readPage(Entity.CATEGORY, null).items();
        assertEquals(2, categories.size());
        assertEquals("Acessorios", categories.get(0).fields().get("name.pt"));
        assertEquals("Accesorios", categories.get(0).fields().get("name.es"));
        assertFalse(categories.get(0).fields().containsKey("secret_field"));
        assertEquals(List.of(new Ref(Entity.CATEGORY, "1")),
                categories.get(1).links().get("parent"));
        assertTrue(categories.get(0).revision().startsWith("2026-12-01T00:00:00Z#"));

        var products = platform.readPage(Entity.PRODUCT, null).items();
        assertEquals("true", products.get(0).fields().get("published"));
        assertEquals(List.of(new Ref(Entity.CATEGORY, "2")),
                products.get(0).links().get("categories"));

        var variants = platform.readPage(Entity.VARIANT, null).items();
        assertEquals("BAL-1", variants.get(0).fields().get("sku"));
        assertEquals("Azul", variants.get(0).fields().get("values"));
        assertEquals(List.of(new Ref(Entity.PRODUCT, "10")), variants.get(0).links().get("product"));
        assertEquals(List.of(new Ref(Entity.PRODUCT_IMAGE, "1000")),
                variants.get(0).links().get("image"));

        var images = platform.readPage(Entity.PRODUCT_IMAGE, null).items();
        assertNotNull(images.get(0).media());
        assertEquals("bolsa.png", images.get(0).media().filename());
        assertEquals(4, images.get(0).media().bytes().length);

        var pages = platform.readPage(Entity.PAGE, null).items();
        assertEquals("cuidados", pages.get(0).fields().get("handle.pt"));

        var coupons = platform.readPage(Entity.COUPON, null).items();
        assertEquals("BALQA10", coupons.get(0).fields().get("code"));
        assertFalse(coupons.get(0).fields().containsKey("used"));
    }

    @Test
    void unsupportedEntitiesAndMissingScopesAreDeclared() {
        var platform = platform(catalog(), Set.of("read_products"));
        assertFalse(platform.capability(Entity.CATEGORY_IMAGE, Action.READ).supported());
        assertFalse(platform.capability(Entity.NATIVE_FIELD, Action.READ).supported());
        assertFalse(platform.capability(Entity.PAGE, Action.READ).supported());
        assertFalse(platform.capability(Entity.COUPON, Action.READ).supported());
        assertTrue(platform.capability(Entity.PRODUCT, Action.READ).supported());
        assertThrows(IllegalStateException.class,
                () -> platform.readPage(Entity.CATEGORY_IMAGE, null));
    }

    @Test
    void writesAreRefusedInThisMilestone() {
        var platform = platform(catalog(), SCOPES);
        var item = platform.readPage(Entity.PRODUCT, null).items().get(0);
        var mutation = new Mutation(new OperationId(INSTALLATION, "snap", "op"),
                Action.UPDATE, item, new Target(item, new Guard(Map.of(), Set.of())));
        assertEquals(Outcome.REJECTED, platform.write(mutation).outcome());
        assertEquals(Effect.UNKNOWN, platform.reconcile(mutation).effect());
    }

    @Test
    void throttlingPropagatesWithRetryAfter() {
        var transport = catalog();
        transport.throttleNext = true;
        var platform = platform(transport, SCOPES);
        var throttled = assertThrows(NuvemshopBackupPlatform.Throttled.class,
                () -> platform.readPage(Entity.CATEGORY, null));
        assertEquals(Duration.ofSeconds(30), throttled.retryAfter());
    }

    @Test
    void paginationCursorAdvances() {
        var transport = new FakeTransport();
        transport.pages.put("/categories#1", "[{\"id\":1,\"name\":{\"pt\":\"A\"}}]");
        transport.pages.put("/categories#2", "[{\"id\":2,\"name\":{\"pt\":\"B\"}}]");
        var platform = platform(transport, SCOPES);
        var first = platform.readPage(Entity.CATEGORY, null);
        assertEquals("2", first.nextCursor());
        var second = platform.readPage(Entity.CATEGORY, first.nextCursor());
        assertEquals(1, second.items().size());
        assertNull(second.nextCursor());
    }

    @Test
    void mediaUrlGuardRejectsSsrfTargets() {
        assertThrows(IllegalStateException.class, () -> NuvemshopBackupPlatform
                .requireSafeMediaUrl(URI.create("http://203.0.113.10/x.png")));
        assertThrows(IllegalStateException.class, () -> NuvemshopBackupPlatform
                .requireSafeMediaUrl(URI.create("https://127.0.0.1/x.png")));
        assertThrows(IllegalStateException.class, () -> NuvemshopBackupPlatform
                .requireSafeMediaUrl(URI.create("https://169.254.169.254/latest/meta-data")));
        assertThrows(IllegalStateException.class, () -> NuvemshopBackupPlatform
                .requireSafeMediaUrl(URI.create("https://10.0.0.5/x.png")));
        assertThrows(IllegalStateException.class, () -> NuvemshopBackupPlatform
                .requireSafeMediaUrl(URI.create("https://user:pass@203.0.113.10/x.png")));
        assertDoesNotThrow(() -> NuvemshopBackupPlatform
                .requireSafeMediaUrl(URI.create("https://203.0.113.10/x.png")));
    }

    @Test
    void inspectIsConservativeForRecreateWithNaturalKey() {
        var transport = catalog();
        transport.pages.put("/products/999#1", "null");
        var platform = platform(transport, SCOPES);
        var desired = new Item(new Ref(Entity.PRODUCT, "999"), "r", null,
                Map.of("handle.pt", "bolsa-qa"), Map.of(), null);
        // Absence + natural key ownership unproven => null guard => CONFLICT upstream.
        assertNull(platform.inspect(desired).guard());
    }
}
