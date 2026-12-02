package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.AWTError;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class LivePreviewArtwork {
    public record FaceImage(int number, int width, int height, boolean hasOverlay) {}

    private static final Set<String> CATALOG_CDNS = Set.of(
            "dcdn-us.mitiendanube.com", "d26lpennugtm8s.cloudfront.net");
    private static final Logger log = LoggerFactory.getLogger(LivePreviewArtwork.class);
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private final Semaphore captures = new Semaphore(3);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Executor executor;

    private final LivePreviewImages images;
    private final ProductionMediaService media;

    public LivePreviewArtwork(JdbcTemplate jdbc, ObjectMapper json,
                              @Qualifier("deploymentBackgroundExecutor") Executor executor, LivePreviewImages images,
                              ProductionMediaService media) {
        this.jdbc = jdbc;
        this.json = json;
        this.executor = executor;
        this.images = images;
        this.media = media;
    }

    /** Called after confirmation commits. The cart response does not wait for artwork. */
    public void scheduleCapture(long storeId, String reference) {
        String id = LivePreviewPurchases.artifact(reference);
        if (id == null || !captures.tryAcquire()) return;
        try {
            executor.execute(() -> {
                try {
                    capture(storeId, id);
                } catch (JsonProcessingException | RuntimeException | AWTError unavailable) {
                    log.warn("Could not persist artwork for a confirmed live preview ({})", unavailable.getClass().getSimpleName());
                } finally {
                    captures.release();
                }
            });
        } catch (RuntimeException unavailable) {
            captures.release();
            log.warn("Could not schedule artwork for a confirmed live preview ({})", unavailable.getClass().getSimpleName());
        }
    }

    private void capture(long storeId, String id) throws JsonProcessingException {
        var snapshots = jdbc.queryForList("""
                select snapshot from live_preview_purchases where store_id=? and id=?
                and expires_at>current_timestamp(6)
                """, String.class, storeId, id);
        if (snapshots.isEmpty()) return;
        var snapshot = json.readValue(snapshots.getFirst(), Snapshot.class);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        var loaded = new HashMap<String, BufferedImage>();
        for (int index = 0; index < snapshot.faces().size() && System.nanoTime() < deadline; index++) {
            var face = snapshot.faces().get(index);
            try {
                var photos = new HashMap<Integer, LivePreviewRaster.PlacedPhoto>();
                for (var photo : snapshot.photos()) {
                    if (photo.face() != index) continue;
                    remainingMillis(deadline);
                    String key = (photo.optionImage() ? "option:" : "upload:") + photo.id();
                    var image = loaded.get(key);
                    if (image == null) {
                        image = photo.optionImage() ? readOption(storeId, photo.id())
                                : images.confirmed(storeId, photo.fieldId(), photo.id());
                        loaded.put(key, image);
                    }
                    photos.put(photo.area(), new LivePreviewRaster.PlacedPhoto(image, photo.pose()));
                }
                var raster = LivePreviewRaster.render(fetch(face.imageUrl(), deadline), face, snapshot.texts(), photos);
                jdbc.update("""
                        insert into live_preview_artwork (purchase_id,face_index,width,height,presentation,overlay)
                        select id,?,?,?,?,? from live_preview_purchases where store_id=? and id=?
                        and expires_at>current_timestamp(6)
                        on duplicate key update face_index=live_preview_artwork.face_index
                        """, index + 1, raster.width(), raster.height(), raster.presentation(), raster.overlay(), storeId, id);
            } catch (IOException unavailable) {
                // Keep the JSON and originals when this face's catalog image cannot be captured.
            }
        }
    }

    private BufferedImage readOption(long storeId, String id) throws IOException {
        try (var input = media.open(storeId, id)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Option image exceeds byte limit");
            return LivePreviewRaster.decodeBuyerImage(bytes);
        } catch (RuntimeException unavailable) {
            throw new IOException("Option image unavailable", unavailable);
        }
    }

    public List<FaceImage> faces(long storeId, ProductionItemService.Key item) {
        return jdbc.query("""
                select a.face_index,a.width,a.height,a.overlay is not null
                from live_preview_artwork a join live_preview_purchases p on p.id=a.purchase_id
                where p.store_id=? and p.order_id=? and p.item_id=? and p.expires_at>current_timestamp(6)
                order by a.face_index
                """, (rs, row) -> new FaceImage(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getBoolean(4)),
                storeId, item.orderId(), item.itemId());
    }

    public byte[] image(long storeId, ProductionItemService.Key item, int face, boolean overlay) {
        String column = overlay ? "a.overlay" : "a.presentation";
        return jdbc.query("""
                select %s from live_preview_artwork a join live_preview_purchases p on p.id=a.purchase_id
                where p.store_id=? and p.order_id=? and p.item_id=? and a.face_index=?
                and p.expires_at>current_timestamp(6) and %s is not null
                """.formatted(column, column), (rs, row) -> rs.getBytes(1), storeId, item.orderId(), item.itemId(), face)
                .stream().findFirst().orElse(null);
    }

    static URI catalogImage(String url) throws IOException {
        if (!LivePreview.validImageUrl(url)) throw new IOException("Invalid catalog image");
        URI uri = URI.create(url);
        if (!CATALOG_CDNS.contains(uri.getHost().toLowerCase(Locale.ROOT))
                || (uri.getPort() != -1 && uri.getPort() != 443) || !uri.getPath().startsWith("/stores/")) {
            throw new IOException("Unrecognized catalog image CDN");
        }
        return uri;
    }

    byte[] fetch(String url, long deadline) throws IOException {
        var connection = (HttpURLConnection) catalogImage(url).toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(Math.min(750, remainingMillis(deadline)));
        connection.setReadTimeout(Math.min(750, remainingMillis(deadline)));
        try {
            if (connection.getResponseCode() != 200 || connection.getContentLengthLong() > MAX_BYTES) {
                throw new IOException("Catalog image unavailable");
            }
            try (var input = connection.getInputStream(); var output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                while (true) {
                    remainingMillis(deadline);
                    int read = input.read(buffer);
                    if (read < 0) return output.toByteArray();
                    if (output.size() + read > MAX_BYTES) throw new IOException("Catalog image exceeds byte limit");
                    output.write(buffer, 0, read);
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static int remainingMillis(long deadline) throws SocketTimeoutException {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw new SocketTimeoutException("Catalog image deadline");
        return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
    }
}
