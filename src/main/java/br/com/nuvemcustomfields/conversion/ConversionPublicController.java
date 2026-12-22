package br.com.nuvemcustomfields.conversion;

import java.time.Instant;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class ConversionPublicController {
    private final ConversionCampaigns campaigns;

    ConversionPublicController(ConversionCampaigns campaigns) {
        this.campaigns = campaigns;
    }

    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}")
    public ResponseEntity<List<ConversionCampaigns.PublishedCampaign>> published(@PathVariable long storeId,
                                                                                  @PathVariable long productId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(campaigns.published(storeId, productId));
    }

    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}/banner")
    ResponseEntity<ConversionCampaigns.BannerWindow> banner(@PathVariable long storeId, @PathVariable long productId) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(campaigns.banner(storeId, productId, Instant.now()));
        } catch (DataAccessException failure) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }
}
