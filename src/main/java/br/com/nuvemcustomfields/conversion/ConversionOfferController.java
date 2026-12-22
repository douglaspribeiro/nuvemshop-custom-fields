package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.complements.ComplementStorefrontController;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import java.util.HashSet;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class ConversionOfferController {
    private final ConversionCampaigns campaigns;
    private final ComplementStorefrontController complements;

    ConversionOfferController(ConversionCampaigns campaigns, ComplementStorefrontController complements) {
        this.campaigns = campaigns;
        this.complements = complements;
    }

    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}/offers")
    ResponseEntity<List<Offer>> offers(@PathVariable long storeId, @PathVariable long productId) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        var fixture = java.util.Arrays.stream(ConversionFixture.values())
                .filter(candidate -> candidate.storeId == storeId).findFirst().orElse(null);
        if (fixture == null || fixture.offer(productId) == null) {
            return response.body(List.of());
        }

        try {
            var published = campaigns.published(storeId, productId);
            if (published.stream().noneMatch(campaign -> campaign.complementId() != null)) {
                return response.body(List.of());
            }
            var displayed = new HashSet<Long>();
            complements.get(storeId, productId).items().forEach(item -> displayed.add(item.productId()));
            complements.standalone(storeId, productId).items().forEach(item -> displayed.add(item.productId()));

            return response.body(published.stream()
                    .filter(campaign -> campaign.complementId() != null && campaign.complementId() != productId)
                    .map(campaign -> resolve(fixture, campaign))
                    .filter(java.util.Objects::nonNull)
                    .filter(offer -> displayed.add(offer.productId()))
                    .toList());
        } catch (DataAccessException failure) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }

    private static Offer resolve(ConversionFixture fixture, ConversionCampaigns.PublishedCampaign campaign) {
        var product = fixture.offer(campaign.complementId());
        if (product == null) return null;
        var available = product.variants().stream().filter(variant -> variant.stock() > 0).toList();
        if (available.isEmpty()) return null;
        return new Offer(campaign.id(), product.id(), product.name(), product.image(), product.productPath(),
                campaign.title(), campaign.message(), campaign.background(), campaign.foreground(),
                StoreLocale.tagFor(fixture.name()), fixture.currency, product.variants().size() > 1, product.nativeSelection(), available);
    }

    record Offer(long campaignId, long productId, String name, String image, String productPath, String title,
                 String message, String background, String foreground, String locale, String currency,
                 boolean chooseVariant, boolean nativeSelection, List<ConversionFixture.Variant> variants) {}
}
