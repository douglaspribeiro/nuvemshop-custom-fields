package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.LivePreviewArtwork;
import br.com.nuvemcustomfields.service.LivePreviewImages;
import br.com.nuvemcustomfields.service.LivePreviewPurchases;
import java.io.IOException;
import java.util.List;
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

    private final LivePreviewImages images;

    public LivePreviewPurchasesController(LivePreviewPurchases purchases, LivePreviewArtwork artwork, LivePreviewImages images) {
        this.purchases = purchases;
        this.artwork = artwork;
        this.images = images;
    }

    public record ImagePreviewRequest(long productId, long variantId, long fieldId, List<String> references) {}

    @PostMapping(value = "/public/stores/{storeId}/buyer-uploads/preview-image", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> image(@PathVariable long storeId, @RequestBody ImagePreviewRequest request,
            @RequestHeader("X-Upload-Session") String uploadSession) {
        try {
            var image = images.temporary(storeId, request.productId(), request.variantId(), request.fieldId(),
                    uploadSession, request.references());
            if (image == null) return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG)
                    .header("X-Content-Type-Options", "nosniff").body(image);
        } catch (IOException unavailable) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }

    public record OptionPreviewRequest(long productId, long variantId, long fieldId, String imageId) {}

    @PostMapping(value = "/public/stores/{storeId}/buyer-uploads/preview-option", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> option(@PathVariable long storeId, @RequestBody OptionPreviewRequest request) {
        try {
            images.checkOption(storeId, request.productId(), request.variantId(), request.fieldId(), request.imageId());
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } catch (IOException unavailable) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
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
