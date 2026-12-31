package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.dto.ProductPage;
import br.com.nuvemcustomfields.dto.ProductSummary;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Real catalog for the editor and real offer resolution for the PDP. The fictional BR/AR
 * catalog is only served while the local homologation gate is on; every other store reads
 * through the Nuvemshop API with its own credential (separate app) or the main app token
 * (same app). Resolved offers are cached briefly so PDP polling does not hit the API on
 * every visitor; campaign pause/publish still reads the database on each request.
 */
@Service
class ConversionCatalog {
    private final ConversionAccess access;
    private final StoreRepository stores;
    private final ConversionInstallationRepository installations;
    private final NuvemshopApiClient api;
    private final Cache<String, Optional<ConversionFixture.Offer>> offers = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();

    ConversionCatalog(ConversionAccess access, StoreRepository stores,
                      ConversionInstallationRepository installations, NuvemshopApiClient api) {
        this.access = access;
        this.stores = stores;
        this.installations = installations;
        this.api = api;
    }

    record StoreContext(String country, String currency) {}

    StoreContext context(long storeId) {
        if (access.fixtureEnabled(storeId)) {
            var fixture = ConversionFixture.forStore(storeId);
            return new StoreContext(fixture.name(), fixture.currency);
        }
        return stores.findByStoreId(storeId)
                .map(store -> new StoreContext(store.getStoreCountryCode(), store.getStoreCurrency()))
                .orElse(new StoreContext(null, null));
    }

    ProductPage page(long storeId, int page, String query) {
        int safePage = Math.max(page, 1);
        int size = access.properties().catalog().size();
        if (access.fixtureEnabled(storeId)) {
            var fixture = ConversionFixture.forStore(storeId);
            String needle = query == null ? "" : query.strip().toLowerCase();
            var filtered = fixture.products.stream()
                    .filter(product -> needle.isEmpty() || product.name().toLowerCase().contains(needle))
                    .toList();
            int from = Math.min((safePage - 1) * size, filtered.size());
            int to = Math.min(from + size, filtered.size());
            return new ProductPage(filtered.subList(from, to), safePage, size, filtered.size(),
                    to < filtered.size(), query);
        }
        var store = credentialStore(storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        try {
            return api.listProducts(store, safePage, size, query);
        } catch (RuntimeException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    /** Summary for an already-selected product that fell outside the current catalog page. */
    ProductSummary summary(long storeId, long productId) {
        if (access.fixtureEnabled(storeId)) {
            return ConversionFixture.forStore(storeId).products.stream()
                    .filter(product -> product.id() == productId).findFirst()
                    .orElse(new ProductSummary(productId, "#" + productId));
        }
        try {
            return credentialStore(storeId).map(store -> api.getProduct(store, productId))
                    .orElse(new ProductSummary(productId, "#" + productId));
        } catch (RuntimeException failure) {
            return new ProductSummary(productId, "#" + productId);
        }
    }

    /**
     * Server-side validation on save: every selected product (and the complement) must exist
     * in this store's catalog and be visible; the complement must have a purchasable variant.
     */
    void validateSelection(long storeId, Set<Long> products, Long complementId) {
        if (access.fixtureEnabled(storeId)) {
            var allowed = ConversionFixture.forStore(storeId).products.stream()
                    .map(ProductSummary::id).collect(java.util.stream.Collectors.toSet());
            if (!allowed.containsAll(products)) throw new CampaignCopy.Invalid("conversion.error.products");
            if (complementId != null && !allowed.contains(complementId)) {
                throw new CampaignCopy.Invalid("conversion.error.complement");
            }
            return;
        }
        for (long productId : products) {
            if (resolve(storeId, productId) == null) throw new CampaignCopy.Invalid("conversion.error.products");
        }
        if (complementId != null) {
            var offer = resolve(storeId, complementId);
            if (offer == null || !offer.available()) throw new CampaignCopy.Invalid("conversion.error.complement");
        }
    }

    /** Published offer resolution; null when the product is gone, hidden or unpurchasable. */
    ConversionFixture.Offer offer(long storeId, long productId) {
        if (access.fixtureEnabled(storeId)) {
            return ConversionFixture.forStore(storeId).offer(productId);
        }
        return offers.get(storeId + ":" + productId,
                key -> Optional.ofNullable(resolve(storeId, productId))).orElse(null);
    }

    void invalidate(long storeId) {
        offers.asMap().keySet().removeIf(key -> key.startsWith(storeId + ":"));
    }

    private ConversionFixture.Offer resolve(long storeId, long productId) {
        var store = credentialStore(storeId).orElse(null);
        if (store == null) return null;
        JsonNode product;
        try {
            product = api.getCatalogProduct(store, productId);
        } catch (RuntimeException failure) {
            return null;
        }
        return toOffer(store, product);
    }

    static ConversionFixture.Offer toOffer(Store store, JsonNode product) {
        long productId = product.path("id").asLong();
        if (productId <= 0) return null;
        String visibility = product.path("visibility").asText("");
        if ("hidden".equals(visibility) || (visibility.isEmpty() && !product.path("published").asBoolean(true))) {
            return null;
        }
        String language = StoreLocale.forCountry(store.getStoreCountryCode()).getLanguage();
        var variants = new ArrayList<ConversionFixture.Variant>();
        for (JsonNode variant : product.path("variants")) {
            long variantId = variant.path("id").asLong();
            if (variantId <= 0 || variant.path("product_id").asLong(productId) != productId) continue;
            String price = price(variant);
            if (price == null) continue;
            Integer stock = variant.path("stock_management").asBoolean(false)
                    && variant.path("stock").isIntegralNumber() ? variant.path("stock").intValue() : null;
            variants.add(new ConversionFixture.Variant(variantId, variantName(variant, language), price, stock));
        }
        if (variants.isEmpty()) return null;
        return new ConversionFixture.Offer(productId, localized(product.path("name"), language, "#" + productId),
                httpsImage(product), httpsPath(product.path("canonical_url").asText(null)), false,
                List.copyOf(variants));
    }

    private static String price(JsonNode variant) {
        for (String field : List.of("promotional_price", "price")) {
            String raw = variant.path(field).asText("").strip();
            if (raw.isEmpty()) continue;
            try {
                var value = new BigDecimal(raw);
                if (value.signum() > 0) return value.toPlainString();
            } catch (NumberFormatException ignored) {
                // Try the regular price.
            }
        }
        return null;
    }

    private static String variantName(JsonNode variant, String language) {
        var names = new ArrayList<String>();
        for (JsonNode value : variant.path("values")) {
            String name = localized(value, language, "");
            if (!name.isBlank()) names.add(name);
        }
        return String.join(" / ", names);
    }

    static String localized(JsonNode node, String language, String fallback) {
        if (node == null || node.isMissingNode() || node.isNull()) return fallback;
        if (node.isTextual()) return node.asText().isBlank() ? fallback : node.asText();
        for (String key : List.of(language, "pt", "es", "en")) {
            String value = node.path(key).asText("");
            if (!value.isBlank()) return value;
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            String value = fields.next().getValue().asText("");
            if (!value.isBlank()) return value;
        }
        return fallback;
    }

    private static String httpsImage(JsonNode product) {
        String selected = null;
        int selectedPosition = Integer.MAX_VALUE;
        for (JsonNode image : product.path("images")) {
            String src = image.path("src").asText("").strip();
            if (!src.startsWith("https://")) continue;
            int position = image.path("position").asInt(Integer.MAX_VALUE);
            if (selected == null || position < selectedPosition) {
                selected = src;
                selectedPosition = position;
            }
        }
        return selected;
    }

    /** Only the path of an HTTPS canonical URL reaches the SDK; never a foreign origin. */
    static String httpsPath(String canonicalUrl) {
        if (canonicalUrl == null || canonicalUrl.isBlank()) return null;
        try {
            var uri = URI.create(canonicalUrl.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getPath() == null || uri.getPath().isBlank()) {
                return null;
            }
            return uri.getRawQuery() == null ? uri.getRawPath() : uri.getRawPath() + "?" + uri.getRawQuery();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Store copy carrying the separate app's own OAuth credential; no main-app fallback. */
    Optional<Store> credentialStore(long storeId) {
        var identity = stores.findByStoreId(storeId).orElse(null);
        if (identity == null || identity.getAccessBlockedAt() != null || identity.isErasurePending()) {
            return Optional.empty();
        }
        var installation = installations.findByStoreId(storeId).filter(ConversionInstallation::active).orElse(null);
        if (installation != null && installation.hasOwnCredential()) {
            return Optional.of(copy(identity, installation.accessToken(), installation.scope()));
        }
        return Optional.empty();
    }

    static Store copy(Store identity, String token, String scope) {
        var store = new Store();
        store.setStoreId(identity.getStoreId());
        store.setStoreName(identity.getStoreName());
        store.setStoreCountryCode(identity.getStoreCountryCode());
        store.setStoreCurrency(identity.getStoreCurrency());
        store.setStoreEmail(identity.getStoreEmail());
        store.setAccessToken(token);
        store.setScope(scope);
        return store;
    }
}
