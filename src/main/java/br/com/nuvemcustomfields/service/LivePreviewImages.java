package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.BuyerStorageProvider;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LivePreviewImages {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    private final JdbcTemplate jdbc;
    private final BuyerFileStorage storage;
    private final StoreRepository stores;
    private final LivePreviewService previews;
    private final PlanLimitService limits;
    private final ProductionMediaService media;
    private static final int MAX_OPTION_BYTES = 4 * 1024 * 1024;
    private final Semaphore renders = new Semaphore(2);

    public LivePreviewImages(JdbcTemplate jdbc, BuyerFileStorage storage, StoreRepository stores,
                             LivePreviewService previews, PlanLimitService limits, ProductionMediaService media) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.stores = stores;
        this.previews = previews;
        this.limits = limits;
        this.media = media;
    }

    private record Access(Store store, PersonalizationRule rule) {}
    private record Source(String type, String bucket, String objectKey, BuyerStorageProvider provider) {}

    public byte[] temporary(long storeId, long productId, long variantId, long fieldId,
                            String token, List<String> references) throws IOException {
        if (token == null || !token.matches("[a-f0-9]{64}") || references == null
                || references.isEmpty() || references.size() > 10) throw missing();
        var access = access(storeId, productId, variantId);
        var rule = access.rule();
        var field = limits.storefrontFields(access.store(), rule.getFields()).stream()
                .filter(item -> Long.valueOf(fieldId).equals(item.getId()) && LivePreviewService.acceptsPhotoField(item))
                .findFirst().orElseThrow(LivePreviewImages::missing);
        if (references.size() > field.getMaxFiles()
                || LivePreviewPurchases.visibleFaces(rule, Set.of(), Set.of(fieldId)).isEmpty()) throw missing();
        var formats = BuyerUploadService.formats(field.getOptionsText());

        String sessionHash = LivePreviewPurchases.digest(token);
        Source firstImage = null;
        for (String reference : references) {
            String id = LivePreviewPurchases.artifact(reference);
            if (id == null) throw missing();
            var files = jdbc.query("""
                    select u.content_type,u.bucket,u.object_key,u.storage_provider
                    from buyer_uploads u join buyer_upload_sessions s
                      on s.store_id=u.store_id and s.session_hash=u.session_hash
                    where u.store_id=? and u.product_id=? and u.field_id=? and u.id=? and u.session_hash=?
                    and u.state in ('TEMPORARY','CART') and u.expires_at>current_timestamp(6)
                    and s.expires_at>current_timestamp(6)
                    """, (row, number) -> source(row), storeId, productId, fieldId, id, sessionHash);
            if (files.isEmpty()) throw missing();
            var file = files.getFirst();
            if (!formats.contains(format(file.type()))) throw missing();
            if (firstImage == null && isImage(file.type())) firstImage = file;
        }
        return firstImage == null ? null : LivePreviewRaster.png(read(firstImage));
    }

    public void checkOption(long storeId, long productId, long variantId, long fieldId, String imageId) throws IOException {
        var access = access(storeId, productId, variantId);
        var rule = access.rule();
        if (LivePreviewPurchases.visibleFaces(rule, Set.of(), Set.of(), Set.of(fieldId)).isEmpty()) throw missing();
        int optionLimit = limits.imageOptionLimit(access.store().getEffectivePlan());
        boolean configured = limits.storefrontFields(access.store(), rule.getFields()).stream()
                .filter(field -> Long.valueOf(fieldId).equals(field.getId()) && LivePreviewService.acceptsOptionField(field))
                .flatMap(field -> field.imageOptions().stream().limit(optionLimit))
                .anyMatch(option -> option.id().equals(imageId));
        if (!configured) throw missing();
        confirmedOption(storeId, imageId);
    }

    BufferedImage confirmedOption(long storeId, String imageId) throws IOException {
        return decode(() -> media.open(storeId, imageId), MAX_OPTION_BYTES);
    }

    private Access access(long storeId, long productId, long variantId) {
        var store = stores.findActiveByStoreId(storeId).filter(OrderProductionService::allowed)
                .orElseThrow(LivePreviewImages::missing);
        if (!releaseFlags.enabled(GlobalReleaseFlags.Flag.ULTRA_PRODUCTION)) throw missing();
        var rule = previews.requireRule(store, productId);
        if (!rule.isEnabled() || (rule.isVariantRestricted() && !rule.getVariantIds().contains(variantId))) throw missing();
        return new Access(store, rule);
    }

    BufferedImage confirmed(long storeId, long fieldId, String id) throws IOException {
        var files = jdbc.query("""
                select content_type,bucket,object_key,storage_provider from buyer_uploads
                where store_id=? and field_id=? and id=?
                and state in ('CART','ORDERED') and expires_at>current_timestamp(6)
                and content_type in ('image/jpeg','image/png')
                """, (row, number) -> source(row), storeId, fieldId, id);
        if (files.isEmpty()) throw new IOException("Confirmed image unavailable");
        return read(files.getFirst());
    }

    static boolean isImage(String type) {
        return "image/jpeg".equals(type) || "image/png".equals(type);
    }

    static String format(String type) {
        if ("image/jpeg".equals(type)) return "JPEG";
        if ("image/png".equals(type)) return "PNG";
        return "application/pdf".equals(type) ? "PDF" : "";
    }

    private static Source source(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Source(row.getString(1), row.getString(2), row.getString(3),
                BuyerStorageProvider.valueOf(row.getString(4)));
    }

    private BufferedImage read(Source file) throws IOException {
        return decode(() -> storage.forProvider(file.provider()).read(file.bucket(), file.objectKey()),
                (int) BuyerUploadPolicy.MAX_FILE_BYTES);
    }

    private BufferedImage decode(Supplier<InputStream> source, int maxBytes) throws IOException {
        try {
            if (!renders.tryAcquire(2, TimeUnit.SECONDS)) throw new IOException("Image processing busy");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Image processing interrupted", interrupted);
        }
        try (var input = source.get()) {
            byte[] bytes = input.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) throw new IOException("Image exceeds byte limit");
            return LivePreviewRaster.decodeBuyerImage(bytes);
        } catch (RuntimeException unavailable) {
            throw new IOException("Image unavailable", unavailable);
        } finally {
            renders.release();
        }
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
