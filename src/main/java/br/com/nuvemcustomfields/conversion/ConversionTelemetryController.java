package br.com.nuvemcustomfields.conversion;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class ConversionTelemetryController {
    private final ConversionCampaigns campaigns;
    private final ConversionEvents events;

    ConversionTelemetryController(ConversionCampaigns campaigns, ConversionEvents events) {
        this.campaigns = campaigns;
        this.events = events;
    }

    @CrossOrigin(originPatterns = "*", methods = RequestMethod.POST)
    @PostMapping("/public/stores/{storeId}/conversion/products/{productId}/events")
    ResponseEntity<Void> event(@PathVariable long storeId, @PathVariable long productId, @RequestBody ConversionEvents.Input event) {
        if (event.campaignId() <= 0 || event.kind() == null || event.eventId() == null || event.eventId().version() != 4) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
        }
        try {
            campaigns.recordEvent(storeId, productId, event);
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } catch (DataAccessException unavailable) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }


    @GetMapping("/public/stores/{storeId}/conversion/products/{productId}/banner-links/{campaignId}/{eventId}")
    ResponseEntity<Void> follow(@PathVariable long storeId, @PathVariable long productId,
                                @PathVariable long campaignId, @PathVariable UUID eventId,
                                @RequestHeader(value = "Sec-Purpose", required = false) String purpose) {
        // Read the authorized destination from the published campaign, never from a visitor-controlled URL.
        if (eventId.version() != 4 || purpose != null && purpose.contains("prefetch")) {
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        }
        var destination = campaigns.bannerLink(storeId, productId, campaignId);
        if (destination.isEmpty()) return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
        try {
            events.record(campaignId, ConversionEvents.Kind.CLICK, eventId, Instant.now());
        } catch (DataAccessException unavailable) {
            // An unavailable counter must not prevent the approved navigation.
        }
        return ResponseEntity.status(HttpStatus.SEE_OTHER).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer").location(URI.create(destination.get())).build();
    }
}
