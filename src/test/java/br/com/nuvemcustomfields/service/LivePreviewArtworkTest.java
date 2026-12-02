package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.entity.LivePreviewComposition.Alignment;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Area;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Face;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Font;
import br.com.nuvemcustomfields.controller.LivePreviewPurchasesController;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Confirmation;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Snapshot;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Text;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class LivePreviewArtworkTest {
    private static final String FIRST = "12345678-1234-1234-1234-123456789abc";
    private static final String SECOND = "12345678-1234-1234-1234-123456789abd";
    private static final String FRONT = "https://dcdn-us.mitiendanube.com/stores/001/234/products/front.webp";
    private static final String BACK = "https://dcdn-us.mitiendanube.com/stores/001/234/products/back.png";

    @Test
    void composesHistoricalTextInItsAreaAndKeepsTheLayerTransparentOutsideIt() throws IOException {
        var base = base(1200, 600);
        var face = new Face("Frente", 1L, FRONT, List.of(area(0), area(25)));
        var art = LivePreviewRaster.render(base, face, List.of(new Text(1, "Nome", "Jose\u0301")));
        var shown = ImageIO.read(new ByteArrayInputStream(art.presentation()));
        var overlay = ImageIO.read(new ByteArrayInputStream(art.overlay()));
        assertThat(art.width()).isEqualTo(1024);
        assertThat(art.height()).isEqualTo(512);
        assertThat(Math.toDegrees(LivePreviewRaster.curveAngle(area(25), 0.125, 32.5)))
                .isCloseTo(-59.98, org.assertj.core.data.Offset.offset(0.01));
        assertThat(shown.getRGB(0, 0)).isEqualTo(Color.WHITE.getRGB());
        assertThat(overlay.getRGB(0, 0)).isZero();
        int visiblePixels = 0;
        for (int y = 0; y < art.height(); y++) {
            for (int x = 0; x < art.width(); x++) {
                if ((overlay.getRGB(x, y) >>> 24) == 0) continue;
                if (x < 102 || x > 922 || y < 102 || y > 410) {
                    throw new AssertionError("Text escaped its configured area");
                }
                visiblePixels++;
            }
        }
        assertThat(visiblePixels).isPositive();
        var withoutText = LivePreviewRaster.render(base, face, List.of(new Text(1, "Nome", " ")));
        assertThat(withoutText.overlay()).isNull();
        assertThat(art.presentation()).isNotEqualTo(withoutText.presentation());
    }

    @Test
    void decodesCatalogWebpAndRejectsOversizedOrInvalidInput() throws IOException {
        byte[] webp = Base64.getDecoder().decode("UklGRiIAAABXRUJQVlA4TBYAAAAvB0ABAAfQ+ca3vv8BgCD8b5uI6H8I");
        var face = new Face("Frente", 1L, FRONT, List.of());
        var raster = LivePreviewRaster.render(webp, face, List.of());
        assertThat(raster.width()).isEqualTo(8);
        assertThat(raster.height()).isEqualTo(6);
        assertThat(raster.overlay()).isNull();
        assertThatThrownBy(() -> LivePreviewRaster.render(new byte[]{1, 2}, face, List.of()))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> LivePreviewRaster.render(base(2900, 2900), face, List.of()))
                .isInstanceOf(IOException.class).hasMessageContaining("dimensions");
    }

    @Test
    void decodesJpegAndPngAndClipsTheTransformedPhotoToItsArea() throws IOException {
        var source = new BufferedImage(640, 320, BufferedImage.TYPE_INT_RGB);
        var brush = source.createGraphics();
        brush.setColor(Color.RED);
        brush.fillRect(0, 0, 640, 320);
        brush.dispose();
        for (String format : List.of("JPEG", "PNG")) {
            var output = new ByteArrayOutputStream();
            ImageIO.write(source, format, output);
            var image = LivePreviewRaster.decodeBuyerImage(output.toByteArray());
            assertThat(image.getWidth()).isEqualTo(512);
            assertThat(image.getHeight()).isEqualTo(256);
            var area = new Area(5L, 25, 25, 50, 50, null, null, null, null, null, null,
                    new br.com.nuvemcustomfields.entity.LivePreviewComposition.PhotoPermissions(true, true, true, true));
            var face = new Face("Frente", 1L, FRONT, List.of(area));
            var pose = new br.com.nuvemcustomfields.entity.LivePreviewComposition.PhotoPose(0, 0, 180, true, 25);
            var raster = LivePreviewRaster.render(base(120, 80), face, List.of(),
                    Map.of(0, new LivePreviewRaster.PlacedPhoto(image, pose)));
            var overlay = ImageIO.read(new ByteArrayInputStream(raster.overlay()));
            assertThat(overlay.getRGB(0, 0)).isZero();
            assertThat(overlay.getRGB(29, 40)).isZero();
            assertThat(overlay.getRGB(90, 40)).isZero();
            assertThat(overlay.getRGB(60, 19)).isZero();
            assertThat(overlay.getRGB(60, 60)).isZero();
            assertThat((overlay.getRGB(60, 40) >> 16) & 255).isGreaterThan(240);
        }
        assertThatThrownBy(() -> LivePreviewRaster.decodeBuyerImage(new byte[] {1, 2, 3}))
                .isInstanceOf(IOException.class);
    }

    @Test
    void paintsTheOptionFromTheSnapshotsRetainedAssetWithinItsArea() throws IOException {
        var jdbc = mock(JdbcTemplate.class);
        var json = new ObjectMapper();
        var media = mock(ProductionMediaService.class);
        var buyerImages = mock(LivePreviewImages.class);
        var artwork = spy(new LivePreviewArtwork(jdbc, json, Runnable::run, buyerImages, media));
        var permissions = new br.com.nuvemcustomfields.entity.LivePreviewComposition.PhotoPermissions(false, true, false, false, true);
        var pose = new br.com.nuvemcustomfields.entity.LivePreviewComposition.PhotoPose(0, 0, 130, false, 0);
        var area = new Area(19L, 25, 25, 50, 50, null, null, null, null, null, null, permissions);
        var face = new Face("Frente", 1L, FRONT, List.of(area));
        var snapshot = new Snapshot(1, List.of(face), List.of(), List.of(),
                List.of(new LivePreviewPurchases.Photo(0, 0, 19, SECOND, pose, true)), List.of());
        when(jdbc.queryForList(contains("where store_id=? and id=?"), eq(String.class), eq(10L), eq(FIRST)))
                .thenReturn(List.of(json.writeValueAsString(snapshot)));
        doReturn(base(240, 160)).when(artwork).fetch(eq(FRONT), anyLong());
        var option = new BufferedImage(24, 16, BufferedImage.TYPE_INT_RGB);
        var brush = option.createGraphics();
        brush.setColor(Color.BLUE);
        brush.fillRect(0, 0, 24, 16);
        brush.dispose();
        when(media.open(10L, SECOND)).thenReturn(new ByteArrayInputStream(LivePreviewRaster.png(option)));
        var overlay = org.mockito.ArgumentCaptor.forClass(byte[].class);

        artwork.scheduleCapture(10L, "NCF-FILE:" + FIRST);

        verify(media).open(10L, SECOND);
        verifyNoInteractions(buyerImages);
        verify(jdbc).update(contains("insert into live_preview_artwork"), eq(1), eq(240), eq(160),
                any(byte[].class), overlay.capture(), eq(10L), eq(FIRST));
        var image = ImageIO.read(new ByteArrayInputStream(overlay.getValue()));
        assertThat(image.getRGB(120, 80)).isEqualTo(Color.BLUE.getRGB());
        assertThat(image.getRGB(59, 80)).isZero();
        assertThat(image.getRGB(180, 80)).isZero();
    }

    @Test
    void capturesEachPurchaseSeparatelyAndPreservesAvailableFacesWhenOneImageFails() throws IOException {
        var jdbc = mock(JdbcTemplate.class);
        var json = new ObjectMapper();
        var pending = new ArrayDeque<Runnable>();
        var artwork = spy(new LivePreviewArtwork(jdbc, json, pending::add, mock(LivePreviewImages.class), mock(ProductionMediaService.class)));
        var faces = List.of(new Face("Frente", 1L, FRONT, List.of(area(0))), new Face("Verso", 2L, BACK, List.of(area(25))));
        doReturn(base(240, 160)).when(artwork).fetch(eq(FRONT), anyLong());
        doThrow(new IOException("Unavailable")).when(artwork).fetch(eq(BACK), anyLong());
        var images = new HashMap<String, byte[]>();
        when(jdbc.update(contains("on duplicate key update"), eq(1), eq(240), eq(160), any(byte[].class),
                any(byte[].class), eq(10L), anyString())).thenAnswer(call -> {
            images.put(call.getArgument(7), call.getArgument(4));
            return 1;
        });
        artwork.scheduleCapture(10, "NCF-FILE:" + FIRST);
        artwork.scheduleCapture(10, "NCF-FILE:" + SECOND);
        artwork.scheduleCapture(11, "NCF-FILE:" + FIRST);
        assertThat(images).isEmpty();

        // Both purchases have been linked before the worker reads their snapshots.
        var orderedSnapshots = Map.of(
                FIRST, json.writeValueAsString(new Snapshot(1, faces, List.of(new Text(1, "Nome", "Ana")), List.of())),
                SECOND, json.writeValueAsString(new Snapshot(1, faces, List.of(new Text(1, "Nome", "Bia")), List.of())));
        when(jdbc.queryForList(contains("where store_id=? and id=?"), eq(String.class), eq(10L), anyString()))
                .thenAnswer(call -> {
                    String sql = call.getArgument(0);
                    assertThat(sql).contains("expires_at>current_timestamp(6)").doesNotContain("order_id");
                    return List.of(orderedSnapshots.get(call.<String>getArgument(3)));
                });
        pending.forEach(Runnable::run);
        assertThat(images).containsOnlyKeys(FIRST, SECOND);
        assertThat(images.get(FIRST)).isNotEqualTo(images.get(SECOND));
        verify(jdbc, times(2)).update(contains("insert into live_preview_artwork"), eq(1), eq(240), eq(160),
                any(byte[].class), any(byte[].class), eq(10L), anyString());
        verify(jdbc, never()).update(contains("insert into live_preview_artwork"), eq(2), anyInt(), anyInt(),
                any(byte[].class), any(), anyLong(), anyString());
    }

    @Test
    void scopesDownloadsToTheExactLiveItemAndDoesNotSubstituteAnAbsentLayer() {
        var jdbc = mock(JdbcTemplate.class);
        var artwork = new LivePreviewArtwork(jdbc, new ObjectMapper(), Runnable::run, mock(LivePreviewImages.class), mock(ProductionMediaService.class));
        var key = new ProductionItemService.Key(40L, 4_000_000_001L);
        when(jdbc.query(contains("p.store_id=? and p.order_id=? and p.item_id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<byte[]>>any(), eq(10L), eq(40L), eq(4_000_000_001L), eq(2)))
                .thenReturn(List.of(new byte[]{1, 2}));
        assertThat(artwork.image(10, key, 2, true)).containsExactly(1, 2);
        assertThat(artwork.image(11, key, 2, true)).isNull();
        assertThat(artwork.image(10, new ProductionItemService.Key(40, 4_000_000_002L), 2, true)).isNull();
        verify(jdbc).query(contains("p.expires_at>current_timestamp(6) and a.overlay is not null"),
                org.mockito.ArgumentMatchers.<RowMapper<byte[]>>any(), eq(10L), eq(40L), eq(4_000_000_001L), eq(2));
    }

    @Test
    void returnsTheCartReferenceWhileCaptureWaitsAndRegardlessOfWorkerFailure() {
        var pending = new ArrayDeque<Runnable>();
        var jdbc = mock(JdbcTemplate.class);
        var purchases = mock(LivePreviewPurchases.class);
        var artwork = new LivePreviewArtwork(jdbc, new ObjectMapper(), pending::add, mock(LivePreviewImages.class), mock(ProductionMediaService.class));
        var controller = new LivePreviewPurchasesController(purchases, artwork, mock(LivePreviewImages.class));
        var confirmation = new Confirmation(20, 30, "revision", Map.of());
        String reference = "NCF-FILE:" + FIRST;
        when(purchases.confirm(10, confirmation, null)).thenReturn(reference);
        when(jdbc.queryForList(contains("select snapshot"), eq(String.class), eq(10L), eq(FIRST)))
                .thenThrow(new IllegalStateException("Unexpected failure"));

        for (int repeat = 0; repeat < 4; repeat++) {
            clearInvocations(jdbc);
            assertThat(controller.confirm(10, confirmation, null).getBody()).containsEntry("reference", reference);
            verifyNoInteractions(jdbc);
            assertThat(pending).hasSize(1);
            pending.remove().run();
            verify(jdbc).queryForList(contains("select snapshot"), eq(String.class), eq(10L), eq(FIRST));
        }
    }

    @Test
    void executorRejectionDoesNotAffectTheConfirmedReference() {
        var jdbc = mock(JdbcTemplate.class);
        var purchases = mock(LivePreviewPurchases.class);
        var executor = mock(java.util.concurrent.Executor.class);
        doThrow(new RejectedExecutionException()).when(executor).execute(any());
        var controller = new LivePreviewPurchasesController(purchases,
                new LivePreviewArtwork(jdbc, new ObjectMapper(), executor, mock(LivePreviewImages.class), mock(ProductionMediaService.class)), mock(LivePreviewImages.class));
        var confirmation = new Confirmation(20, 30, "revision", Map.of());
        String reference = "NCF-FILE:" + FIRST;
        when(purchases.confirm(10, confirmation, null)).thenReturn(reference);

        for (int repeat = 0; repeat < 4; repeat++) {
            assertThat(controller.confirm(10, confirmation, null).getBody()).containsEntry("reference", reference);
        }
        verify(executor, times(4)).execute(any());
        verifyNoInteractions(jdbc);
    }

    @Test
    void onlyFetchesHttpsFromKnownCatalogOrigins() throws IOException {
        assertThat(LivePreviewArtwork.catalogImage(FRONT).getHost()).isEqualTo("dcdn-us.mitiendanube.com");
        assertThat(LivePreviewArtwork.catalogImage("https://d26lpennugtm8s.cloudfront.net/stores/a.jpg").getHost())
                .isEqualTo("d26lpennugtm8s.cloudfront.net");
        for (String url : List.of("http://dcdn-us.mitiendanube.com/stores/a.jpg",
                "https://dcdn-us.mitiendanube.com:8080/stores/a.jpg",
                "https://dcdn-us.mitiendanube.com.example.com/stores/a.jpg", "https://127.0.0.1/stores/a.jpg",
                "https://name@dcdn-us.mitiendanube.com/stores/a.jpg")) {
            assertThatThrownBy(() -> LivePreviewArtwork.catalogImage(url)).isInstanceOf(IOException.class);
        }
    }

    private static Area area(int curve) {
        return new Area(1L, 10, 20, 80, 60, Font.SANS, "#114488", 10, Alignment.CENTER, 13, curve);
    }

    private static byte[] base(int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
