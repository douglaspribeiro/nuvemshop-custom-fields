package br.com.nuvemcustomfields.conversion;

import java.time.Instant;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class ConversionPublicController {
    private final ConversionCampaigns campaigns;
    private final ConversionAccess access;

    ConversionPublicController(ConversionCampaigns campaigns, ConversionAccess access) {
        this.campaigns = campaigns;
        this.access = access;
    }

    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}")
    public ResponseEntity<List<ConversionCampaigns.PublishedCampaign>> published(@PathVariable long storeId,
                                                                                  @PathVariable long productId) {
        if (!access.enabled(storeId)) {
            return ResponseEntity.status(404).cacheControl(CacheControl.noStore()).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(campaigns.published(storeId, productId));
    }

    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}/banner")
    ResponseEntity<ConversionCampaigns.BannerWindow> banner(@PathVariable long storeId, @PathVariable long productId) {
        if (!access.enabled(storeId)) {
            return ResponseEntity.status(404).cacheControl(CacheControl.noStore()).build();
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(campaigns.banner(storeId, productId, Instant.now()));
        } catch (DataAccessException failure) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }
}
