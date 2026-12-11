package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.ProductPage;
import br.com.nuvemcustomfields.dto.ProductSummary;
import br.com.nuvemcustomfields.dto.StoreProfile;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
public class NuvemshopApiClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(NuvemshopApiClient.class);

    public static final int DEFAULT_PER_PAGE = 50;
    private static final int MAX_PER_PAGE = 200;

    /** Teto de paginas ao varrer colecoes pequenas (scripts/webhooks); evita loop infinito se a API repetir paginas. */
    private static final int MAX_PAGES_SWEEP = 20;

    private final NuvemshopProperties properties;
    private final RestClient restClient;

    @org.springframework.beans.factory.annotation.Autowired
    public NuvemshopApiClient(NuvemshopProperties properties, RestClient.Builder builder,
            @org.springframework.beans.factory.annotation.Value("${nuvemshop.api.read-timeout-ms:10000}") int readTimeout) {
        this(properties, boundedBuilder(builder, readTimeout));
    }

    private static RestClient.Builder boundedBuilder(RestClient.Builder builder, int readTimeout) {
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).build());
        factory.setReadTimeout(java.time.Duration.ofMillis(readTimeout));
        return builder.clone().requestFactory(factory);
    }

    public NuvemshopApiClient(NuvemshopProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        this.restClient = builder.defaultHeader("User-Agent", properties.userAgent()).build();
    }

    public ProductPage listProducts(Store store, int page, int perPage, String query) {
        int safePage = Math.max(page, 1);
        int safePerPage = Math.clamp(perPage, 1, MAX_PER_PAGE);
        String safeQuery = (query == null || query.isBlank()) ? null : query.strip();

        LOGGER.info(
                "nuvemshop.api.list_products.start store_id={} page={} per_page={} query_present={}",
                store.getStoreId(),
                safePage,
                safePerPage,
                safeQuery != null
        );

        // toUri() em vez de toUriString(): RestClient re-encoda Strings e o `q` sairia com %2520.
        URI uri = UriComponentsBuilder.fromUriString(properties.apiBaseUrl())
                .path("/v1/{storeId}/products")
                .queryParam("page", safePage)
                .queryParam("per_page", safePerPage)
                .queryParam("sort_by", "name-ascending")
                .queryParam("fields", "id,name,images")
                .queryParamIfPresent("q", Optional.ofNullable(safeQuery))
                .encode()
                .buildAndExpand(store.getStoreId())
                .toUri();

        ResponseEntity<JsonNode> response;
        try {
            response = restClient.get()
                    .uri(uri)
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .retrieve()
                    .toEntity(JsonNode.class);
        } catch (RuntimeException ex) {
            logRestFailure("nuvemshop.api.list_products.error", store.getStoreId(), ex);
            throw ex;
        }

        JsonNode body = arrayBody(response.getBody());
        if (body == null) {
            LOGGER.warn(
                    "nuvemshop.api.list_products.unexpected_response store_id={} page={} response_present={}",
                    store.getStoreId(),
                    safePage,
                    response.getBody() != null
            );
            return ProductPage.empty(safePage, safePerPage, safeQuery);
        }

        List<ProductSummary> products = new ArrayList<>();
        for (JsonNode product : body) {
            products.add(new ProductSummary(product.path("id").asLong(), localizedName(product.path("name"), "Produto sem nome"), productImageUrl(product)));
        }

        long totalCount = totalCount(response.getHeaders());
        boolean hasNext = hasNextPage(response.getHeaders(), safePage, safePerPage, products.size(), totalCount);

        LOGGER.info(
                "nuvemshop.api.list_products.done store_id={} page={} products_count={} total_count={} has_next={}",
                store.getStoreId(),
                safePage,
                products.size(),
                totalCount,
                hasNext
        );
        return new ProductPage(products, safePage, safePerPage, totalCount, hasNext, safeQuery);
    }

    private String productImageUrl(JsonNode product) {
        String selected = null;
        int selectedPosition = Integer.MAX_VALUE;
        for (JsonNode image : product.path("images")) {
            String src = image.path("src").asText("").trim();
            if (!src.startsWith("https://") && !src.startsWith("http://")) continue;
            int position = image.path("position").asInt(Integer.MAX_VALUE);
            if (selected == null || position < selectedPosition) {
                selected = src.startsWith("http://") ? "https://" + src.substring(7) : src;
                selectedPosition = position;
            }
        }
        return selected;
    }

    public Map<Long, String> productImages(Store store, List<Long> productIds) {
        if (productIds.isEmpty()) return Map.of();
        String ids = productIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        URI uri = UriComponentsBuilder.fromUriString(properties.apiBaseUrl())
                .path("/v1/{storeId}/products")
                .queryParam("ids", ids)
                .queryParam("fields", "id,images")
                .encode().buildAndExpand(store.getStoreId()).toUri();
        JsonNode products = arrayBody(restClient.get().uri(uri)
                .header("Authentication", "bearer " + store.getAccessToken())
                .retrieve().body(JsonNode.class));
        if (products == null) return Map.of();

        Map<Long, String> images = new HashMap<>();
        for (JsonNode product : products) {
            long id = product.path("id").asLong();
            String image = productImageUrl(product);
            if (image != null && productIds.contains(id)) images.put(id, image);
        }
        return Map.copyOf(images);
    }

    public String getStoreName(Store store) {
        return getStoreProfile(store).name();
    }

    public String getStorePublicUrl(Store store) {
        if (!store.isActive() || store.getAccessToken() == null || store.getAccessToken().isBlank()) return null;
        JsonNode response = restClient.get()
                .uri(properties.apiBaseUrl() + "/v1/{storeId}/store?fields=url_with_protocol,original_domain", store.getStoreId())
                .header("Authentication", "bearer " + store.getAccessToken())
                .retrieve().body(JsonNode.class);
        if (response == null) return null;
        for (String field : List.of("url_with_protocol", "original_domain")) {
            String value = response.path(field).asText("").strip();
            if (value.isEmpty()) continue;
            if (field.equals("original_domain") && !value.contains("://")) value = "https://" + value;
            try {
                URI url = URI.create(value);
                if (("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme()))
                        && url.getHost() != null && url.getUserInfo() == null) return url.toASCIIString();
            } catch (IllegalArgumentException ignored) { /* Try the original store domain. */ }
        }
        return null;
    }

    public List<String> getStoreContactPhones(Store store) {
        if (!store.isActive() || store.getAccessToken() == null || store.getAccessToken().isBlank()) return List.of();
        JsonNode response = restClient.get()
                .uri(properties.apiBaseUrl() + "/v1/{storeId}/store?fields=whatsapp_phone_number,phone", store.getStoreId())
                .header("Authentication", "bearer " + store.getAccessToken())
                .retrieve().body(JsonNode.class);
        if (response == null) return List.of();
        return List.of(response.path("whatsapp_phone_number").asText(""), response.path("phone").asText(""));
    }

    public StoreProfile getStoreProfile(Store store) {
        LOGGER.info("nuvemshop.api.get_store.start store_id={}", store.getStoreId());
        try {
            JsonNode response = restClient.get()
                    .uri(properties.apiBaseUrl() + "/v1/{storeId}/store?fields=name,country,main_currency,email,contact_email", store.getStoreId())
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .retrieve()
                    .body(JsonNode.class);
            String name = localizedName(response == null ? null : response.path("name"), "Loja sem nome");
            String countryCode = normalizeCountry(countryCode(response));
            String currency = normalizeCurrency(firstText(response, "main_currency", "currency"));
            String email = firstText(response, "email", "contact_email");
            if ((currency == null || currency.isBlank()) && countryCode != null) {
                currency = currencyForCountry(countryCode);
            }
            LOGGER.info(
                    "nuvemshop.api.get_store.done store_id={} store_name_present={} country={} currency={}",
                    store.getStoreId(),
                    !name.isBlank(),
                    countryCode,
                    currency
            );
            return new StoreProfile(name, countryCode, currency, email);
        } catch (RuntimeException ex) {
            logRestFailure("nuvemshop.api.get_store.error", store.getStoreId(), ex);
            throw ex;
        }
    }

    public JsonNode listWebhooks(Store store) {
        return sweepAllPages("nuvemshop.api.list_webhooks", store, "/v1/{storeId}/webhooks");
    }

    public void createWebhook(Store store, String event, String url) {
        LOGGER.info("nuvemshop.api.create_webhook.start store_id={} event={} url={}", store.getStoreId(), event, url);
        try {
            restClient.post()
                    .uri(properties.apiBaseUrl() + "/v1/{storeId}/webhooks", store.getStoreId())
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .body(Map.of("event", event, "url", url))
                    .retrieve()
                    .toBodilessEntity();
            LOGGER.info("nuvemshop.api.create_webhook.done store_id={} event={}", store.getStoreId(), event);
        } catch (RuntimeException ex) {
            logRestFailure("nuvemshop.api.create_webhook.error", store.getStoreId(), ex);
            throw ex;
        }
    }

    public JsonNode listScripts(Store store) {
        return sweepAllPages("nuvemshop.api.list_scripts", store, "/v1/{storeId}/scripts");
    }

    public void deleteScript(Store store, Long scriptId) {
        LOGGER.info("nuvemshop.api.delete_script.start store_id={} script_id={}", store.getStoreId(), scriptId);
        try {
            restClient.delete()
                    .uri(properties.apiBaseUrl() + "/v1/{storeId}/scripts/{scriptId}", store.getStoreId(), scriptId)
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .retrieve()
                    .toBodilessEntity();
            LOGGER.info("nuvemshop.api.delete_script.done store_id={} script_id={}", store.getStoreId(), scriptId);
        } catch (RuntimeException ex) {
            logRestFailure("nuvemshop.api.delete_script.error", store.getStoreId(), ex);
            throw ex;
        }
    }

    public void createScript(Store store, Long scriptId) {
        LOGGER.info("nuvemshop.api.create_script.start store_id={} script_id={}", store.getStoreId(), scriptId);
        try {
            restClient.post()
                    .uri(properties.apiBaseUrl() + "/v1/{storeId}/scripts", store.getStoreId())
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .body(Map.of("script_id", scriptId, "query_params", "{\"store\":\"" + store.getStoreId() + "\"}"))
                    .retrieve()
                    .toBodilessEntity();
            LOGGER.info("nuvemshop.api.create_script.done store_id={}", store.getStoreId());
        } catch (RuntimeException ex) {
            logRestFailure("nuvemshop.api.create_script.error", store.getStoreId(), ex);
            throw ex;
        }
    }

    public JsonNode listRecentOrders(Store store) {
        LOGGER.info("nuvemshop.api.list_recent_orders.start store_id={}", store.getStoreId());
        try {
            // Dashboard mostra apenas a primeira pagina de pedidos recentes; nao precisa varrer o historico.
            JsonNode response = restClient.get()
                    .uri(properties.apiBaseUrl() + "/v1/{storeId}/orders?page=1&per_page={perPage}", store.getStoreId(), DEFAULT_PER_PAGE)
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .retrieve()
                    .body(JsonNode.class);
            LOGGER.info("nuvemshop.api.list_recent_orders.done store_id={} response_present={}", store.getStoreId(), response != null);
            return response;
        } catch (RuntimeException ex) {
            logRestFailure("nuvemshop.api.list_recent_orders.error", store.getStoreId(), ex);
            throw ex;
        }
    }

    public JsonNode ordersByNumber(Store store, String number) {
        var matches = JsonNodeFactory.instance.arrayNode();
        for (int page = 1; page <= MAX_PAGES_SWEEP; page++) {
            URI uri = UriComponentsBuilder.fromUriString(properties.apiBaseUrl())
                    .path("/v1/{storeId}/orders")
                    .queryParam("q", number).queryParam("page", page).queryParam("per_page", DEFAULT_PER_PAGE)
                    .buildAndExpand(store.getStoreId()).toUri();
            JsonNode orders = readOrdersPage(store, uri, page - 1);
            if (orders == null || !orders.isArray()) return null;
            // q also matches customer names and emails. Only expose an exact order number.
            for (JsonNode order : orders) {
                if (number.equals(order.path("number").asText())) return matches.add(order);
            }
            if (orders.size() < DEFAULT_PER_PAGE) return matches;
        }
        return null; // An incomplete search cannot establish absence.
    }

    public JsonNode getOrder(Store store,long orderId) {
        return restClient.get().uri(properties.apiBaseUrl()+"/v1/{storeId}/orders/{id}",store.getStoreId(),orderId)
                .header("Authentication","bearer "+store.getAccessToken()).retrieve().body(JsonNode.class);
    }

    public record ProductVariant(Long id, String name, String price) {}

    public java.util.List<ProductVariant> listProductVariants(Store store, long productId) {
        return productVariants(store, productId, getCatalogProduct(store, productId));
    }

    static java.util.List<ProductVariant> productVariants(Store store, long productId, JsonNode product) {
        var variants = new java.util.ArrayList<ProductVariant>();
        for (JsonNode variant : product.path("variants")) {
            if (variant.path("id").asLong() <= 0 || variant.path("product_id").asLong(productId) != productId) continue;
            var names = new java.util.ArrayList<String>();
            String language = br.com.nuvemcustomfields.i18n.StoreLocale.forCountry(store.getStoreCountryCode()).getLanguage();
            for (JsonNode value : variant.path("values")) {
                String preferred = value.path(language).asText("");
                names.add(preferred.isBlank() ? localizedName(value, "") : preferred);
            }
            variants.add(new ProductVariant(variant.path("id").asLong(), String.join(" / ", names), variant.path("price").asText()));
        }
        return java.util.List.copyOf(variants);
    }

    public ProductSummary getProduct(Store store,long productId) {
        JsonNode product = getCatalogProduct(store, productId);
        return new ProductSummary(productId, localizedName(product.path("name"), "Produto"), productImageUrl(product));
    }

    public JsonNode getCatalogProduct(Store store, long productId) {
        JsonNode product = restClient.get()
                .uri(properties.apiBaseUrl() + "/v1/{storeId}/products/{id}", store.getStoreId(), productId)
                .header("Authentication", "bearer " + store.getAccessToken())
                .retrieve().body(JsonNode.class);
        if (product == null || product.path("id").asLong() != productId) {
            throw new IllegalArgumentException("template.product.invalid");
        }
        return product;
    }

    public JsonNode getCatalogProductBySku(Store store, String sku) {
        return restClient.get()
                .uri(properties.apiBaseUrl() + "/v1/{storeId}/products/sku/{sku}", store.getStoreId(), sku)
                .header("Authentication", "bearer " + store.getAccessToken())
                .retrieve().body(JsonNode.class);
    }

    public JsonNode createCatalogProduct(Store store, Map<String, ?> product) {
        return restClient.post()
                .uri(properties.apiBaseUrl() + "/v1/{storeId}/products", store.getStoreId())
                .header("Authentication", "bearer " + store.getAccessToken())
                .body(product).retrieve().body(JsonNode.class);
    }

    public JsonNode listTemplateBatchProducts(Store store,int page) {
        return restClient.get().uri(properties.apiBaseUrl()+"/v1/{store}/products?page={page}&per_page=100&fields=id,name,categories,brand",store.getStoreId(),page)
                .header("Authentication","bearer "+store.getAccessToken()).retrieve().body(JsonNode.class);
    }

    /** Pagina pedidos para a sincronizacao historica, sem manter dados pessoais no app. */
    public JsonNode listOrdersForSales(Store store, int page, int perPage, Instant createdMin,
                                       Instant createdMax, Instant updatedMin, Instant updatedMax) {
        URI uri = UriComponentsBuilder.fromUriString(properties.apiBaseUrl())
                .path("/v1/{storeId}/orders")
                .queryParam("page", page)
                .queryParam("per_page", perPage)
                .queryParamIfPresent("created_at_min", Optional.ofNullable(createdMin))
                .queryParamIfPresent("created_at_max", Optional.ofNullable(createdMax))
                .queryParamIfPresent("updated_at_min", Optional.ofNullable(updatedMin))
                .queryParamIfPresent("updated_at_max", Optional.ofNullable(updatedMax))
                .encode()
                .buildAndExpand(store.getStoreId())
                .toUri();
        return readOrdersPage(store, uri, page > 0 ? page - 1 : -1);
    }

    private JsonNode readOrdersPage(Store store, URI uri, int expectedLastPage) {
        try {
            return restClient.get()
                    .uri(uri)
                    .header("Authentication", "bearer " + store.getAccessToken())
                    .retrieve()
                    .body(JsonNode.class);
        } catch (HttpClientErrorException.NotFound ex) {
            // A página cheia pode exigir uma consulta extra. Aceite apenas o marcador da página anterior.
            // Outros 404 continuam sendo erros reais e precisam ser propagados.
            if (expectedLastPage >= 0) {
                try {
                    JsonNode error = ex.getResponseBodyAs(JsonNode.class);
                    if (error != null && ("Last page is " + expectedLastPage).equals(error.path("description").asText())) {
                        return JsonNodeFactory.instance.arrayNode();
                    }
                } catch (RuntimeException ignored) {
                    // Preserve o 404 original se a resposta nao for JSON valido.
                }
            }
            throw ex;
        }
    }

    /**
     * Varre todas as paginas de uma colecao pequena (scripts/webhooks) e concatena num unico array.
     * Sem isso a chamada silenciosamente retornava so a primeira pagina (per_page default = 30).
     */
    private ArrayNode sweepAllPages(String event, Store store, String path) {
        LOGGER.info("{}.start store_id={}", event, store.getStoreId());
        ArrayNode all = JsonNodeFactory.instance.arrayNode();
        int page = 1;
        while (page <= MAX_PAGES_SWEEP) {
            URI uri = UriComponentsBuilder.fromUriString(properties.apiBaseUrl())
                    .path(path)
                    .queryParam("page", page)
                    .queryParam("per_page", MAX_PER_PAGE)
                    .encode()
                    .buildAndExpand(store.getStoreId())
                    .toUri();

            ResponseEntity<JsonNode> response;
            try {
                response = restClient.get()
                        .uri(uri)
                        .header("Authentication", "bearer " + store.getAccessToken())
                        .retrieve()
                        .toEntity(JsonNode.class);
            } catch (RuntimeException ex) {
                logRestFailure(event + ".error", store.getStoreId(), ex);
                throw ex;
            }

            JsonNode items = arrayBody(response.getBody());
            if (items == null) {
                LOGGER.warn(
                        "{}.unexpected_response store_id={} page={} response_present={}",
                        event,
                        store.getStoreId(),
                        page,
                        response.getBody() != null
                );
                break;
            }
            items.forEach(all::add);
            if (!hasNextPage(response.getHeaders(), page, MAX_PER_PAGE, items.size(), totalCount(response.getHeaders()))) {
                break;
            }
            page++;
        }
        if (page > MAX_PAGES_SWEEP) {
            LOGGER.warn("{}.page_limit_reached store_id={} max_pages={}", event, store.getStoreId(), MAX_PAGES_SWEEP);
        }
        LOGGER.info("{}.done store_id={} items_count={} pages_read={}", event, store.getStoreId(), all.size(), Math.min(page, MAX_PAGES_SWEEP));
        return all;
    }

    /**
     * A API responde array puro na maioria dos recursos, mas alguns vem envelopados em
     * `{"result": [...]}`. Desembrulhar aqui e obrigatorio: devolver vazio faria o
     * chamador concluir que nada esta instalado e recriar scripts/webhooks duplicados.
     */
    private JsonNode arrayBody(JsonNode body) {
        if (body == null) {
            return null;
        }
        if (body.isArray()) {
            return body;
        }
        JsonNode result = body.path("result");
        return result.isArray() ? result : null;
    }

    private long totalCount(HttpHeaders headers) {
        String raw = headers.getFirst("X-Total-Count");
        if (raw == null || raw.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    /**
     * Prioriza o header Link (rel="next"), que e a fonte oficial da Nuvemshop.
     * Sem ele, cai para X-Total-Count e, por ultimo, para a heuristica "pagina cheia".
     */
    private boolean hasNextPage(HttpHeaders headers, int page, int perPage, int itemsInPage, long totalCount) {
        String link = headers.getFirst(HttpHeaders.LINK);
        if (link != null && !link.isBlank()) {
            return link.contains("rel=\"next\"") || link.contains("rel=next");
        }
        if (totalCount >= 0) {
            return (long) page * perPage < totalCount;
        }
        return itemsInPage == perPage;
    }

    private void logRestFailure(String event, Long storeId, RuntimeException ex) {
        if (ex instanceof RestClientResponseException responseException) {
            LOGGER.error(
                    "{} store_id={} status={} response_body={}",
                    event,
                    storeId,
                    responseException.getStatusCode(),
                    truncate(responseException.getResponseBodyAsString()),
                    ex
            );
            return;
        }
        LOGGER.error("{} store_id={} message={}", event, storeId, ex.getMessage(), ex);
    }

    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    private static String localizedName(JsonNode nameNode, String fallback) {
        if (nameNode == null || nameNode.isMissingNode() || nameNode.isNull()) {
            return fallback;
        }
        if (nameNode.isTextual()) {
            return nameNode.asText();
        }
        String portuguese = nameNode.path("pt").asText(null);
        if (portuguese != null && !portuguese.isBlank()) {
            return portuguese;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = nameNode.fields();
        while (fields.hasNext()) {
            String value = fields.next().getValue().asText();
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return fallback;
    }

    private String countryCode(JsonNode response) {
        String country = firstText(response, "country_code", "country", "main_country");
        if (country != null && !country.isBlank()) {
            return country;
        }
        JsonNode countryNode = response == null ? null : response.path("country");
        country = firstText(countryNode, "code", "iso_code", "country_code");
        if (country != null && !country.isBlank()) {
            return country;
        }
        String locale = firstText(response, "locale");
        if (locale != null && locale.contains("_")) {
            return locale.substring(locale.lastIndexOf('_') + 1);
        }
        if (locale != null && locale.contains("-")) {
            return locale.substring(locale.lastIndexOf('-') + 1);
        }
        return null;
    }

    private String firstText(JsonNode node, String... fields) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.path(field);
            String text = textValue(value);
            if (text != null && !text.isBlank()) {
                return text;
            }
        }
        return null;
    }

    private String textValue(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isTextual()) {
            return value.asText();
        }
        if (value.isObject()) {
            String code = firstText(value, "code", "iso_code", "currency", "id");
            if (code != null && !code.isBlank()) {
                return code;
            }
        }
        return value.asText(null);
    }

    private String normalizeCountry(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip().toUpperCase();
        return normalized.length() > 2 ? normalized.substring(0, 2) : normalized;
    }

    private String normalizeCurrency(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip().toUpperCase();
        return normalized.length() > 3 ? normalized.substring(0, 3) : normalized;
    }

    private String currencyForCountry(String countryCode) {
        return switch (countryCode) {
            case "BR" -> "BRL";
            case "AR" -> "ARS";
            case "CL" -> "CLP";
            case "MX" -> "MXN";
            case "CO" -> "COP";
            default -> null;
        };
    }
}
