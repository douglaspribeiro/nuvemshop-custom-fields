package br.com.nuvemcustomfields.service;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.controller.LivePreviewPurchasesController;
import br.com.nuvemcustomfields.entity.BuyerStorageProvider;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class LivePreviewImagesTest {
    private static final long STORE = 7, PRODUCT = 45, FIELD = 19, VARIANT = 2;
    private static final String ID = "12345678-1234-1234-1234-123456789abc";
    private static final String TOKEN = "a".repeat(64);
    private static final List<String> REFERENCES = List.of("NCF-FILE:" + ID);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BuyerFileStorage storage = mock(BuyerFileStorage.class);
    private final ProductionMediaService media = mock(ProductionMediaService.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final PersonalizationRuleRepository rules = mock(PersonalizationRuleRepository.class);
    private final PlanLimitService limits = mock(PlanLimitService.class);
    private final Store store = mock(Store.class);
    private final PersonalizationRule rule = mock(PersonalizationRule.class);
    private final PersonalizationField field = new PersonalizationField();

    @BeforeEach
    void configure() {
        when(stores.findActiveByStoreId(anyLong())).thenReturn(Optional.of(store));
        when(store.isActive()).thenReturn(true);
        when(store.getStoreId()).thenReturn(STORE);
        when(store.getEffectivePlan()).thenReturn(PlanType.PREMIUM_ULTRA);
        when(rules.findWithFieldsByStoreIdAndProductId(anyLong(), anyLong())).thenReturn(Optional.of(rule));
        when(rule.isEnabled()).thenReturn(true);
        when(rule.isVariantRestricted()).thenReturn(true);
        when(rule.getVariantIds()).thenReturn(List.of(VARIANT));
        field.setFieldType(FieldType.FILE_UPLOAD);
        ReflectionTestUtils.setField(field, "id", FIELD);
        var area = new LivePreviewComposition.Area(FIELD, 10, 10, 80, 80, null, null, null, null, null, null,
                new LivePreviewComposition.PhotoPermissions(false, false, false, false));
        var face = new LivePreviewComposition.Face("Frente", 1L, "https://cdn.example.test/image.jpg", List.of(area));
        when(rule.getLivePreviewFacesJson()).thenReturn(new LivePreviewComposition(List.of(face)).toJson());
        var fields = List.of(field);
        when(rule.getFields()).thenReturn(fields);
        when(limits.storefrontFields(store, fields)).thenReturn(fields);
    }

    @Test
    void restrictsTheImageToItsStoreProductFieldVariantAndUploadSession() throws Exception {
        source("image/png");
        when(storage.forProvider(BuyerStorageProvider.AWS_S3)).thenReturn(storage);
        byte[] original = LivePreviewRaster.png(new BufferedImage(600, 300, BufferedImage.TYPE_INT_ARGB));
        when(storage.read("private", "original")).thenReturn(new ByteArrayInputStream(original));
        var images = images(true);
        var png = ImageIO.read(new ByteArrayInputStream(images.temporary(STORE, PRODUCT, VARIANT, FIELD, TOKEN, REFERENCES)));
        assertThat(png.getWidth()).isEqualTo(512);
        assertThat(png.getHeight()).isEqualTo(256);

        assertThatThrownBy(() -> images.temporary(8, PRODUCT, VARIANT, FIELD, TOKEN, REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> images.temporary(STORE, 46, VARIANT, FIELD, TOKEN, REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> images.temporary(STORE, PRODUCT, 3, FIELD, TOKEN, REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> images.temporary(STORE, PRODUCT, VARIANT, 20, TOKEN, REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> images.temporary(STORE, PRODUCT, VARIANT, FIELD, "b".repeat(64), REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        verify(storage, times(1)).read("private", "original");
    }

    @Test
    void rejectsImagesWhenDisabledOrNoLongerAllowedAndLeavesPdfAsAnOriginal() throws Exception {
        assertThatThrownBy(() -> images(false).temporary(STORE, PRODUCT, VARIANT, FIELD, TOKEN, REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        source("application/pdf");
        var enabled = images(true);
        assertThat(enabled.temporary(STORE, PRODUCT, VARIANT, FIELD, TOKEN, REFERENCES)).isNull();
        field.setOptionsText("JPEG");
        source("image/png");
        assertThatThrownBy(() -> enabled.temporary(STORE, PRODUCT, VARIANT, FIELD, TOKEN, REFERENCES))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        verifyNoInteractions(storage);
    }

    @Test
    void confirmsAnOptionOnlyWhenTheLinkedImageCanBeDecoded() throws Exception {
        field.setFieldType(FieldType.IMAGE_SELECT);
        field.setImageOptionsJson("""
                [{"id":"12345678-1234-1234-1234-123456789abc","label":"Floral"}]
                """);
        when(limits.imageOptionLimit(PlanType.PREMIUM_ULTRA)).thenReturn(25);
        var area = new LivePreviewComposition.Area(FIELD, 10, 10, 80, 80, null, null, null, null, null, null,
                new LivePreviewComposition.PhotoPermissions(false, false, false, false, true));
        var face = new LivePreviewComposition.Face("Frente", 1L, "https://cdn.example.test/image.jpg", List.of(area));
        when(rule.getLivePreviewFacesJson()).thenReturn(new LivePreviewComposition(List.of(face)).toJson());
        var enabled = images(true);
        var controller = new LivePreviewPurchasesController(mock(LivePreviewPurchases.class), mock(LivePreviewArtwork.class), enabled);
        var request = new LivePreviewPurchasesController.OptionPreviewRequest(PRODUCT, VARIANT, FIELD, ID);
        byte[] png = LivePreviewRaster.png(new BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB));
        when(media.open(STORE, ID)).thenReturn(new ByteArrayInputStream(png), new ByteArrayInputStream(new byte[]{1, 2, 3}));

        assertThatThrownBy(() -> enabled.checkOption(STORE, PRODUCT, VARIANT + 1, FIELD, ID))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> enabled.checkOption(STORE, PRODUCT, VARIANT, FIELD, ID + "x"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> images(false).checkOption(STORE, PRODUCT, VARIANT, FIELD, ID))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        verifyNoInteractions(media);

        assertThat(controller.option(STORE, request).getStatusCode().value()).isEqualTo(204);
        assertThat(controller.option(STORE, request).getStatusCode().value()).isEqualTo(503);
        verify(media, times(2)).open(STORE, ID);
    }

    private LivePreviewImages images(boolean enabled) {
        var release = new ReleaseFlagFixture(ULTRA_PRODUCTION, NEW_UPLOAD_FORMATS);
        release.set(LIVE_PREVIEW, enabled);
        var access = new LivePreviewAccess(release.flags());
        var previews = release.inject(new LivePreviewService(access, rules, mock(NuvemshopApiClient.class)));
        return release.inject(new LivePreviewImages(jdbc, storage, stores, previews, limits, media));
    }

    private void source(String type) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString(1)).thenReturn(type);
        when(row.getString(2)).thenReturn("private");
        when(row.getString(3)).thenReturn("original");
        when(row.getString(4)).thenReturn("AWS_S3");
        when(jdbc.query(contains("join buyer_upload_sessions"), any(RowMapper.class),
                eq(STORE), eq(PRODUCT), eq(FIELD), eq(ID), eq(LivePreviewPurchases.digest(TOKEN))))
                .thenAnswer(invocation -> List.of(invocation.getArgument(1, RowMapper.class).mapRow(row, 0)));
    }
}
