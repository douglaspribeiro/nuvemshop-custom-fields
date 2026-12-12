package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.LivePreviewArtwork;
import br.com.nuvemcustomfields.service.LivePreviewPurchases;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LivePreviewPurchasesController {
    private final LivePreviewPurchases purchases;
    private final LivePreviewArtwork artwork;

    public LivePreviewPurchasesController(LivePreviewPurchases purchases, LivePreviewArtwork artwork) {
        this.purchases = purchases;
        this.artwork = artwork;
    }

    @PostMapping(value = "/public/stores/{storeId}/buyer-uploads/composition", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> confirm(@PathVariable long storeId,
            @RequestBody LivePreviewPurchases.Confirmation confirmation,
            @RequestHeader(value = "X-Upload-Session", required = false) String uploadSession) {
        String reference = purchases.confirm(storeId, confirmation, uploadSession);
        artwork.scheduleCapture(storeId, reference);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("reference", reference));
    }
}
