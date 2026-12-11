package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.testsupport.TestRestClients;
import br.com.nuvemcustomfields.dto.ProductSummary;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class NuvemshopApiClientTest {

    @Test
    void loadsMainImagesForOnlyTheRequestedProductsInOneRequest() {
        var builder = TestRestClients.jackson2Builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new NuvemshopApiClient(properties(), builder);
        server.expect(requestTo("https://api.example.com/v1/123/products?ids=101,102,103&fields=id,images"))
                .andExpect(method(GET))
                .andExpect(header("Authentication", "bearer store-token"))
                .andRespond(withSuccess("""
                        [
                          {"id":101,"images":[{"position":2,"src":"https://cdn.example.com/second.png"},
                                              {"position":1,"src":"http://cdn.example.com/first.png"}]},
                          {"id":102,"images":[]},
                          {"id":999,"images":[{"src":"https://cdn.example.com/other.png"}]}
                        ]
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.productImages(store(), List.of(101L, 102L, 103L)))
                .hasSize(1)
                .containsEntry(101L, "https://cdn.example.com/first.png");
        server.verify();
    }

    @Test
    void orderSearchUsesStoreCredentialsAndReturnsOnlyExactNumber() {
        var builder = TestRestClients.jackson2Builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new NuvemshopApiClient(properties(), builder);
        server.expect(requestTo("https://api.example.com/v1/123/orders?q=887&page=1&per_page=50"))
                .andExpect(header("Authentication", "bearer store-token"))
                .andRespond(withSuccess("""
                        [{"number":1887},{"number":887}]
                        """, MediaType.APPLICATION_JSON));
        var result = client.ordersByNumber(store(), "887");
        assertThat(result.size()).isOne();
        assertThat(result.get(0).path("number").asText()).isEqualTo("887");
        server.verify();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 2})
    void returnsEmptyArrayWhenApiReportsThePreviousPageAsLast(int page) {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);

        server.expect(requestTo("https://api.example.com/v1/123/orders?page=" + page + "&per_page=200"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":404,\"description\":\"Last page is " + (page - 1) + "\"}"));

        assertThat(client.listOrdersForSales(store(), page, 200, null, null, null, null))
                .isEmpty();
        server.verify();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"code\":404,\"description\":\"Store not found\"}",
            "{\"code\":404,\"description\":\"Last page is 0\"}",
            "{\"code\":404,\"description\":\"Last page is 1 (cached)\"}",
            "not-json"
    })
    void otherOrdersNotFoundErrorsArePropagated(String response) {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);

        server.expect(requestTo("https://api.example.com/v1/123/orders?page=2&per_page=200"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(response));

        assertThatThrownBy(() -> client.listOrdersForSales(store(), 2, 200, null, null, null, null))
                .isInstanceOf(HttpClientErrorException.NotFound.class);
        server.verify();
    }

    @Test
    void readsStoreProfileCountryAndCurrency() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);
        Store store = new Store();
        store.setStoreId(123L);
        store.setAccessToken("store-token");

        server.expect(requestTo("https://api.example.com/v1/123/store?fields=name,country,main_currency,email,contact_email"))
                .andExpect(method(GET))
                .andExpect(header("Authentication", "bearer store-token"))
                .andRespond(withSuccess("""
                        {
                          "name": { "es": "Tienda Test" },
                          "country": "AR",
                          "main_currency": "ARS",
                          "email": "owner@example.com"
                        }
                        """, MediaType.APPLICATION_JSON));

        var profile = client.getStoreProfile(store);

        assertThat(profile.name()).isEqualTo("Tienda Test");
        assertThat(profile.countryCode()).isEqualTo("AR");
        assertThat(profile.currency()).isEqualTo("ARS");
        assertThat(profile.email()).isEqualTo("owner@example.com");
        server.verify();
    }

    @Test
    void listProductsSendsPaginationParamsAndReadsTotalCount() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);

        server.expect(requestTo("https://api.example.com/v1/123/products?page=2&per_page=50&sort_by=name-ascending&fields=id,name,images"))
                .andExpect(method(GET))
                .andExpect(header("Authentication", "bearer store-token"))
                .andRespond(withSuccess("""
                        [
                          { "id": 10, "name": { "pt": "Caneca" }, "images": [
                            { "src": "https://cdn.example.com/second.jpg", "position": 2 },
                            { "src": "http://cdn.example.com/main.jpg", "position": 1 }
                          ] },
                          { "id": 11, "name": "Camiseta" }
                        ]
                        """, MediaType.APPLICATION_JSON)
                        .headers(headers("X-Total-Count", "137")));

        var page = client.listProducts(store(), 2, 50, null);

        assertThat(page.items().get(0).imageUrl()).isEqualTo("https://cdn.example.com/main.jpg");
        assertThat(page.items().get(1).imageUrl()).isNull();
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.perPage()).isEqualTo(50);
        assertThat(page.totalCount()).isEqualTo(137L);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.hasPrevious()).isTrue();
        assertThat(page.items()).extracting(ProductSummary::name).containsExactly("Caneca", "Camiseta");
        server.verify();
    }

    @Test
    void listProductsForwardsSearchQueryAndDetectsLastPageFromLinkHeader() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);

        server.expect(requestTo("https://api.example.com/v1/123/products?page=1&per_page=50&sort_by=name-ascending&fields=id,name,images&q=caneca%20azul"))
                .andExpect(method(GET))
                .andRespond(withSuccess("[{ \"id\": 10, \"name\": \"Caneca azul\" }]", MediaType.APPLICATION_JSON)
                        .headers(headers("Link", "<https://api.example.com/v1/123/products?page=1>; rel=\"first\"")));

        var page = client.listProducts(store(), 1, 50, "  caneca azul  ");

        assertThat(page.query()).isEqualTo("caneca azul");
        assertThat(page.hasNext()).isFalse();
        assertThat(page.hasPrevious()).isFalse();
        assertThat(page.totalKnown()).isFalse();
        server.verify();
    }

    @Test
    void listScriptsSweepsEveryPage() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);

        server.expect(requestTo("https://api.example.com/v1/123/scripts?page=1&per_page=200"))
                .andExpect(method(GET))
                .andRespond(withSuccess("[{ \"id\": 1 }]", MediaType.APPLICATION_JSON)
                        .headers(headers("Link", "<https://api.example.com/v1/123/scripts?page=2>; rel=\"next\"")));
        server.expect(requestTo("https://api.example.com/v1/123/scripts?page=2&per_page=200"))
                .andExpect(method(GET))
                .andRespond(withSuccess("[{ \"id\": 2 }]", MediaType.APPLICATION_JSON));

        JsonNode scripts = client.listScripts(store());

        assertThat(scripts.isArray()).isTrue();
        assertThat(scripts).hasSize(2);
        assertThat(scripts.get(0).path("id").asInt()).isEqualTo(1);
        assertThat(scripts.get(1).path("id").asInt()).isEqualTo(2);
        server.verify();
    }

    /**
     * Regressao: com o envelope {"result": [...]} a varredura devolvia lista vazia e o
     * chamador reinstalava scripts/webhooks duplicados.
     */
    @Test
    void listScriptsUnwrapsResultEnvelope() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        NuvemshopApiClient client = new NuvemshopApiClient(properties(), builder);

        server.expect(requestTo("https://api.example.com/v1/123/scripts?page=1&per_page=200"))
                .andExpect(method(GET))
                .andRespond(withSuccess("{ \"result\": [{ \"id\": 7100 }] }", MediaType.APPLICATION_JSON));

        JsonNode scripts = client.listScripts(store());

        assertThat(scripts).hasSize(1);
        assertThat(scripts.get(0).path("id").asInt()).isEqualTo(7100);
        server.verify();
    }

    private HttpHeaders headers(String name, String value) {
        HttpHeaders headers = new HttpHeaders();
        headers.add(name, value);
        return headers;
    }

    @Test
    void publicStoreLinkUsesMainUrlAndFallsBackToOriginalDomainSafely() {
        for (var entry : java.util.Map.of(
                "{\"url_with_protocol\":\"https://moda.example.com\"}", "https://moda.example.com",
                "{\"original_domain\":\"moda.lojavirtualnuvem.com.br\"}", "https://moda.lojavirtualnuvem.com.br",
                "{\"url_with_protocol\":\"javascript:alert(1)\",\"original_domain\":\"moda.mitiendanube.com\"}", "https://moda.mitiendanube.com").entrySet()) {
            var builder=TestRestClients.jackson2Builder();var server=MockRestServiceServer.bindTo(builder).build();
            var client=new NuvemshopApiClient(properties(),builder);
            server.expect(requestTo("https://api.example.com/v1/123/store?fields=url_with_protocol,original_domain"))
                    .andExpect(header("Authentication","bearer store-token"))
                    .andRespond(withSuccess(entry.getKey(),MediaType.APPLICATION_JSON));
            assertThat(client.getStorePublicUrl(store())).isEqualTo(entry.getValue());server.verify();
        }
    }

    @Test
    void missingOrUnsafeUrlsAreNotRenderedAndRevokedTokensAreNotUsed() {
        var builder=TestRestClients.jackson2Builder();var server=MockRestServiceServer.bindTo(builder).build();
        var client=new NuvemshopApiClient(properties(),builder);
        server.expect(requestTo("https://api.example.com/v1/123/store?fields=url_with_protocol,original_domain"))
                .andRespond(withSuccess("{\"url_with_protocol\":\"javascript:alert(1)\"}",MediaType.APPLICATION_JSON));
        assertThat(client.getStorePublicUrl(store())).isNull();
        var inactive=store();inactive.setUninstalledAt(java.time.Instant.now());
        assertThat(client.getStorePublicUrl(inactive)).isNull();
        var noToken=store();noToken.setAccessToken(null);assertThat(client.getStorePublicUrl(noToken)).isNull();server.verify();
    }

    @Test
    void listProductVariantsLocalizesValuesFiltersMismatchesAndHandlesEmptyValues() {
        var builder = TestRestClients.jackson2Builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new NuvemshopApiClient(properties(), builder);

        String payload = """
                {
                  "id": 456,
                  "variants": [
                    {"id": 101, "product_id": 456, "price": "50.00", "values": [{"pt": "Azul", "es": "Azul"}, {"pt": "Sem estampa", "es": "Sin estampa"}]},
                    {"id": 102, "product_id": 456, "price": "60.00", "values": []},
                    {"id": 0, "product_id": 456, "price": "10.00", "values": [{"pt": "Invalida"}]},
                    {"id": 103, "product_id": 999, "price": "70.00", "values": [{"pt": "Outro produto"}]}
                  ]
                }
                """;

        Store brStore = store();
        brStore.setStoreCountryCode("BR");
        server.expect(requestTo("https://api.example.com/v1/123/products/456"))
                .andExpect(header("Authentication", "bearer store-token"))
                .andRespond(withSuccess(payload, MediaType.APPLICATION_JSON));

        var brVariants = client.listProductVariants(brStore, 456L);
        assertThat(brVariants).containsExactly(
                new NuvemshopApiClient.ProductVariant(101L, "Azul / Sem estampa", "50.00"),
                new NuvemshopApiClient.ProductVariant(102L, "", "60.00")
        );

        server.verify();
        server.reset();
        Store arStore = store();
        arStore.setStoreCountryCode("AR");
        server.expect(requestTo("https://api.example.com/v1/123/products/456"))
                .andExpect(header("Authentication", "bearer store-token"))
                .andRespond(withSuccess(payload, MediaType.APPLICATION_JSON));

        var arVariants = client.listProductVariants(arStore, 456L);
        assertThat(arVariants).containsExactly(
                new NuvemshopApiClient.ProductVariant(101L, "Azul / Sin estampa", "50.00"),
                new NuvemshopApiClient.ProductVariant(102L, "", "60.00")
        );
        server.verify();
    }

    private Store store() {
        Store store = new Store();
        store.setStoreId(123L);
        store.setAccessToken("store-token");
        return store;
    }

    private NuvemshopProperties properties() {
        return new NuvemshopProperties(
                "client-123",
                "secret",
                "https://app.example.com/oauth/callback",
                "https://example.com/{clientId}/authorize",
                "https://example.com/token",
                "https://api.example.com",
                "https://app.example.com",
                "billing",
                "tests",
                "",
                "",
                ""
        );
    }
}
