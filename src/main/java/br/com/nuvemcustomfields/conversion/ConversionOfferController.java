package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.complements.ComplementStorefrontController;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class ConversionOfferController {
    static final String ACCESS_REMAINING = "X-Conversion-Access-Ms";

    private final ConversionCampaigns campaigns;
    private final ComplementStorefrontController complements;
    private final ConversionAccess access;
    private final ConversionCatalog catalog;

    ConversionOfferController(ConversionCampaigns campaigns, ComplementStorefrontController complements,
                              ConversionAccess access, ConversionCatalog catalog) {
        this.campaigns = campaigns;
        this.complements = complements;
        this.access = access;
        this.catalog = catalog;
    }

    @CrossOrigin(originPatterns = "*", exposedHeaders = ACCESS_REMAINING)
    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}/offers")
    ResponseEntity<List<Offer>> offers(@PathVariable long storeId, @PathVariable long productId) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (!access.enabled(storeId)) {
            return ResponseEntity.status(404).cacheControl(CacheControl.noStore()).build();
        }

        try {
            var window = campaigns.publishedOffers(storeId, productId);
            if (window.campaigns().stream().noneMatch(campaign -> campaign.complementId() != null)) {
                return response.body(List.of());
            }
            var displayed = new HashSet<Long>();
            complements.get(storeId, productId).items().forEach(item -> displayed.add(item.productId()));
            complements.standalone(storeId, productId).items().forEach(item -> displayed.add(item.productId()));

            var offers = window.campaigns().stream()
                    .filter(campaign -> campaign.complementId() != null && campaign.complementId() != productId)
                    .map(campaign -> resolve(storeId, campaign))
                    .filter(java.util.Objects::nonNull)
                    .filter(offer -> displayed.add(offer.productId()))
                    .toList();
            if (window.accessUntil() != null) {
                long remaining = Duration.between(Instant.now(), window.accessUntil()).toMillis();
                if (remaining <= 0) return response.body(List.of());
                response.header(ACCESS_REMAINING, Long.toString(remaining));
            }
            return response.body(offers);
        } catch (DataAccessException failure) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }

    private Offer resolve(long storeId, ConversionCampaigns.PublishedCampaign campaign) {
        var product = catalog.offer(storeId, campaign.complementId());
        if (product == null) return null;
        var available = product.variants().stream().filter(ConversionFixture.Variant::inStock).toList();
        if (available.isEmpty()) return null;
        var context = catalog.context(storeId);
        return new Offer(campaign.id(), product.id(), product.name(), product.image(), product.productPath(),
                campaign.title(), campaign.message(), campaign.background(), campaign.foreground(),
                StoreLocale.tagFor(context.country()), context.currency(), product.variants().size() > 1,
                product.nativeSelection(), available);
    }

    record Offer(long campaignId, long productId, String name, String image, String productPath, String title,
                 String message, String background, String foreground, String locale, String currency,
                 boolean chooseVariant, boolean nativeSelection, List<ConversionFixture.Variant> variants) {}
}
