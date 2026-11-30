package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.entity.LivePreviewComposition.Alignment;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Area;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Face;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Font;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Snapshot;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Text;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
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
    void capturesEachPurchaseSeparatelyAndPreservesAvailableFacesWhenOneImageFails() throws IOException {
        var jdbc = mock(JdbcTemplate.class);
        var json = new ObjectMapper();
        var artwork = spy(new LivePreviewArtwork(jdbc, json));
        var faces = List.of(new Face("Frente", 1L, FRONT, List.of(area(0))), new Face("Verso", 2L, BACK, List.of(area(25))));
        doReturn(base(240, 160)).when(artwork).fetch(eq(FRONT), anyLong());
        doThrow(new IOException("Unavailable")).when(artwork).fetch(eq(BACK), anyLong());
        when(jdbc.queryForList(contains("where store_id=? and id=? and order_id is null"), eq(String.class), eq(10L), eq(FIRST)))
                .thenReturn(List.of(json.writeValueAsString(new Snapshot(1, faces, List.of(new Text(1, "Nome", "Ana")), List.of()))));
        when(jdbc.queryForList(contains("where store_id=? and id=? and order_id is null"), eq(String.class), eq(10L), eq(SECOND)))
                .thenReturn(List.of(json.writeValueAsString(new Snapshot(1, faces, List.of(new Text(1, "Nome", "Bia")), List.of()))));
        var images = new HashMap<String, byte[]>();
        when(jdbc.update(contains("on duplicate key update"), eq(1), eq(240), eq(160), any(byte[].class),
                any(byte[].class), eq(10L), anyString())).thenAnswer(call -> {
            images.put(call.getArgument(7), call.getArgument(4));
            return 1;
        });
        artwork.capture(10, "NCF-FILE:" + FIRST);
        artwork.capture(10, "NCF-FILE:" + SECOND);
        artwork.capture(11, "NCF-FILE:" + FIRST);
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
        var artwork = new LivePreviewArtwork(jdbc, new ObjectMapper());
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
