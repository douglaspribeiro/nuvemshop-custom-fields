package br.com.nuvemcustomfields.controller;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.IntegrationLogService;
import br.com.nuvemcustomfields.service.LivePreviewAccess;
import br.com.nuvemcustomfields.service.LivePreviewPurchases;
import br.com.nuvemcustomfields.service.LivePreviewService;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.PlanLimitService;
import br.com.nuvemcustomfields.service.StorefrontCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class LivePreviewTest {
    private final PersonalizationRuleRepository rules = mock(PersonalizationRuleRepository.class);
    private final NuvemshopApiClient api = mock(NuvemshopApiClient.class);
    private final FeatureAccessProperties features = new FeatureAccessProperties("7:live-preview");
    private final ReleaseFlagFixture release = new ReleaseFlagFixture(LIVE_PREVIEW, ULTRA_PRODUCTION, NEW_UPLOAD_FORMATS);
    private final LivePreviewAccess access = new LivePreviewAccess(release.flags());
    private final LivePreviewService service = release.inject(new LivePreviewService(access, rules, api));
    private final Store owner = store(7L);
    private final PersonalizationRule ownerRule = rule(7L, 91L);
    private final LivePreview saved = new LivePreview(123L, "https://cdn.example.test/example.jpg", 91L, 10, 20, 70, 40);

    @Test
    void globalFlagRequiresAnActiveInstallation() {
        assertThat(new LivePreviewService(new LivePreviewAccess(new ReleaseFlagFixture().flags()), rules, api).available(owner)).isFalse();
        assertThat(service.available(owner)).isTrue();
        assertThat(service.available(store(8L))).isTrue();
        owner.setUninstalledAt(Instant.now());
        assertThat(service.available(owner)).isFalse();
        assertThatThrownBy(() -> service.requireRule(owner, 45L))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(rules, api);
    }

    @Test
    void rejectsFieldsFromOtherProductsAndTextAreasOutsideTheImage() {
        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        ownerRule.setLivePreview(saved);
        assertThatThrownBy(() -> service.save(owner, 45L,
                new LivePreview(123L, saved.imageUrl(), 92L, 10, 20, 70, 40)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.save(owner, 45L,
                new LivePreview(123L, saved.imageUrl(), 91L, 90, 20, 70, 40)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);
        service.save(owner, 45L, null);
        assertThat(ownerRule.getLivePreview()).isNull();
    }

    @Test
    void editorOnlyAcceptsASelectedCatalogImageForTheAuthorizedProduct() throws Exception {
        var stores = mock(AdminStoreService.class);
        var controller = new LivePreviewController(stores, service);
        var session = new MockHttpSession();
        when(stores.requireCurrentStore(session)).thenReturn(owner);
        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        when(api.getCatalogProduct(owner, 45L)).thenReturn(new ObjectMapper().readTree("""
                {"images":[{"id":123,"src":"http://cdn.example.test/example.jpg","position":1}]}
                """));
        var model = new ExtendedModelMap();
        assertThat(controller.edit(45L, session, model)).isEqualTo("admin/live-preview");
        var token = (String) model.get("previewToken");
        assertThat(token).isNotBlank();
        assertThatThrownBy(() -> controller.remove(45L, "wrong", session, new RedirectAttributesModelMap()))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        var flash = new RedirectAttributesModelMap();
        controller.save(45L, token, 456L, 91L, 10, 20, 70, 40, session, flash);
        assertThat(flash.getFlashAttributes().get("previewError")).isEqualTo("live.preview.invalid");
        assertThat(ownerRule.getLivePreview()).isNull();
        controller.save(45L, token, 123L, 91L, 10, 20, 70, 40, session, new RedirectAttributesModelMap());
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);
        assertThatThrownBy(() -> controller.edit(46L, session, new ExtendedModelMap()))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        when(stores.requireCurrentStore(session)).thenReturn(store(8L));
        assertThatThrownBy(() -> controller.remove(45L, token, session, new RedirectAttributesModelMap()))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pt-BR", "es-AR"})
    void editorRendersLocalizedFormAndEscapesMerchantLabels(String locale) {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.setMessageSource(messages);
        var servletContext = new MockServletContext();
        var exchange = JakartaServletWebApplication.buildApplication(servletContext)
                .buildExchange(new MockHttpServletRequest(servletContext), new MockHttpServletResponse());
        var context = new WebContext(exchange, Locale.forLanguageTag(locale));
        context.setVariable("store", owner);
        context.setVariable("appsMenuVisible", false);
        context.setVariable("productComplementsVisible", false);
        context.setVariable("hasFields", true);
        context.setVariable("rule", ownerRule);
        context.setVariable("previewToken", "test-operation-token");
        context.setVariable("textFields", ownerRule.getFields());
        context.setVariable("catalogImages", List.of(new LivePreviewService.CatalogImage(123L, saved.imageUrl(), 1)));
        context.setVariable("previewError", "live.preview.invalid");
        context.setVariable("maxFaces", LivePreviewComposition.MAX_FACES);
        context.setVariable("maxAreas", LivePreviewComposition.MAX_AREAS);
        context.setVariable("maxCompositionBytes", LivePreviewComposition.MAX_JSON_BYTES);
        context.setVariable("composition", LivePreviewComposition.ofLegacy(saved, "\"<script>Loja</script>").toJson());
        ownerRule.getFields().getFirst().setLabel("Texto <b>da loja</b>");
        var html = engine.process("admin/live-preview", context);
        assertThat(html).contains("action=\"/admin/products/45/live-preview\"", "value=\"test-operation-token\"",
                "Texto &lt;b&gt;da loja&lt;/b&gt;", "data-max-faces=\"4\"", "&lt;script&gt;Loja&lt;/script&gt;",
                "data-max-composition-bytes=\"65535\"",
                locale.startsWith("pt") ? "Selecione uma imagem deste produto" : "Elegí una imagen de este producto",
                locale.startsWith("pt") ? "data-too-large=\"A composição excede o tamanho máximo"
                        : "data-too-large=\"La composición supera el tamaño máximo");
    }

    @Test
    void globalPreviewToggleRechecksWarmCacheAcrossTwoInstallations() throws Exception {
        var anotherStore = store(8L);
        var anotherRule = rule(8L, 91L);
        ownerRule.setLivePreview(saved);
        anotherRule.setLivePreview(new LivePreview(456L, "https://cdn.example.test/other.jpg", 91L, 10, 20, 70, 40));
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        configureStorefront(stores, limits, owner, ownerRule);
        configureStorefront(stores, limits, anotherStore, anotherRule);
        var controller = publicController(stores, limits);

        var secondController = publicController(stores, limits);
        var visible = controller.getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(visible.livePreview().imageUrl()).isEqualTo(saved.imageUrl());
        assertThat(visible.withComplements().livePreview()).isEqualTo(visible.livePreview());
        assertThat(secondController.getFields(8L, 45L, "", new MockHttpServletRequest()).livePreview().imageUrl())
                .isEqualTo("https://cdn.example.test/other.jpg");

        release.set(LIVE_PREVIEW, false);
        var hidden = controller.getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(hidden.enabled()).isTrue();
        assertThat(hidden.fields()).isEqualTo(visible.fields());
        assertThat(hidden.livePreview()).isNull();
        assertThat(secondController.getFields(8L, 45L, "", new MockHttpServletRequest()).livePreview()).isNull();
        assertThat(new ObjectMapper().writeValueAsString(hidden)).doesNotContain("livePreview");
        assertThatThrownBy(() -> service.requireRule(owner, 45L))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);

        release.set(LIVE_PREVIEW, true);
        assertThat(controller.getFields(7L, 45L, "", new MockHttpServletRequest()).livePreview()).isEqualTo(visible.livePreview());
        assertThat(secondController.getFields(8L, 45L, "", new MockHttpServletRequest()).livePreview()).isNotNull();
    }

    @Test
    void warmStorefrontHidesConditionalTargetsAndUsesOnlyEnabledUploadFormats() {
        var source = new PersonalizationField();
        source.setLabel("Personalizar");
        source.setFieldType(FieldType.SELECT);
        source.setOptionsText("Sim");
        ReflectionTestUtils.setField(source, "id", 92L);
        var target = ownerRule.getFields().getFirst();
        target.setRequired(true);
        target.setConditionSourceId(92L);
        target.setConditionOption("Sim");
        var file = new PersonalizationField();
        file.setLabel("Arquivo");
        file.setFieldType(FieldType.FILE_UPLOAD);
        file.setOptionsText("JPEG\nWEBP");
        ReflectionTestUtils.setField(file, "id", 93L);
        ownerRule.getFields().addAll(List.of(source, file));
        ownerRule.setLivePreview(saved);
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        configureStorefront(stores, limits, owner, ownerRule);
        var controller = publicController(stores, limits);

        release.set(FIELD_CONDITIONS, true);
        var visible = controller.getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(visible.fields().getFirst().visibilityCondition()).isNotNull();
        assertThat(visible.fields().getLast().options()).containsExactly("JPEG", "WEBP");
        release.set(FIELD_CONDITIONS, false);
        release.set(NEW_UPLOAD_FORMATS, false);
        var paused = controller.getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(paused.fields()).extracting(FieldResponse::id).containsExactly(92L, 93L);
        assertThat(paused.fields().getLast().options()).containsExactly("JPEG");
        assertThat(paused.livePreview()).isNull();
        assertThat(target.getConditionSourceId()).isEqualTo(92L);
        assertThat(file.getOptionsText()).isEqualTo("JPEG\nWEBP");

        release.set(FIELD_CONDITIONS, true);
        release.set(NEW_UPLOAD_FORMATS, true);
        assertThat(controller.getFields(7L, 45L, "", new MockHttpServletRequest())).isEqualTo(visible);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void invalidAreaOrRemovedFieldOnlyHidesPreview(boolean invalidArea) {
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        ownerRule.setLivePreview(invalidArea
                ? new LivePreview(123L, saved.imageUrl(), 91L, 10, 90, 70, 40)
                : new LivePreview(123L, saved.imageUrl(), 92L, 10, 20, 70, 40));
        configureStorefront(stores, limits, owner, ownerRule);
        var result = publicController(stores, limits).getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(result.enabled()).isTrue();
        assertThat(result.fields()).hasSize(1);
        assertThat(result.livePreview()).isNull();
    }

    @Test
    void loadsAndEditsTheLegacyFaceWithoutRequiringBackfill() {
        ownerRule.setLivePreview(saved);
        assertThat(ownerRule.getLivePreviewFacesJson()).isNull();
        var legacy = LivePreviewComposition.fromJson(service.editorComposition(ownerRule)).faces().getFirst();
        assertThat(legacy.legacy()).isEqualTo(saved);
        assertThat(legacy.areas().getFirst().rotation()).isZero();

        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        var upgraded = new LivePreviewComposition(List.of(new LivePreviewComposition.Face(
                "Frente", saved.imageId(), null, legacy.areas())));
        service.saveComposition(owner, 45L, upgraded, new LivePreviewService.Catalog(
                List.of(new LivePreviewService.CatalogImage(123L, saved.imageUrl(), 1)), List.of()));
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);
        assertThat(LivePreviewComposition.fromJson(ownerRule.getLivePreviewFacesJson()).faces().getFirst().name())
                .isEqualTo("Frente");
        assertThatThrownBy(() -> service.save(owner, 45L, saved)).isInstanceOf(IllegalArgumentException.class);
        service.save(owner, 45L, null);
        assertThat(ownerRule.getLivePreview()).isNull();
        assertThat(ownerRule.getLivePreviewFacesJson()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"999,91,20,7,30,0,#ffffff", "123,999,20,7,30,0,#ffffff",
            "123,91,90,7,30,0,#ffffff", "123,91,20,16,30,0,#ffffff", "123,91,20,7,91,0,#ffffff",
            "123,91,20,7,30,-61,#ffffff", "123,91,20,7,30,0,transparent"})
    void rejectsInvalidFacesWithoutPartiallyUpdatingTheProduct(
            long imageId, long fieldId, int left, int size, int degrees, int curve, String color) {
        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        ownerRule.setLivePreview(saved);
        var front = LivePreviewComposition.ofLegacy(saved, "Frente").faces().getFirst();
        var badArea = new LivePreviewComposition.Area(fieldId, left, 10, 60, 30, LivePreviewComposition.Font.SERIF,
                color, size, LivePreviewComposition.Alignment.END, degrees, curve);
        var back = new LivePreviewComposition.Face("Verso", imageId, null, List.of(badArea));
        var draft = new LivePreviewComposition(List.of(front, back));
        var catalog = new LivePreviewService.Catalog(List.of(new LivePreviewService.CatalogImage(123L, saved.imageUrl(), 1)), List.of());
        assertThatThrownBy(() -> service.saveComposition(owner, 45L, draft, catalog)).isInstanceOf(IllegalArgumentException.class);
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);
        assertThat(ownerRule.getLivePreviewFacesJson()).isNull();
    }

    @Test
    void savesTwoFacesWithCatalogUrlsAndExposesOnlyVisibleFieldsToTheGrantedInstallation() {
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        configureStorefront(stores, limits, owner, ownerRule);
        var front = LivePreviewComposition.ofLegacy(saved, "Frente").faces().getFirst();
        var curve = new LivePreviewComposition.Area(91L, 15, 10, 60, 30, LivePreviewComposition.Font.MONO,
                "#345abc", 6, LivePreviewComposition.Alignment.END, -30, 55);
        var back = new LivePreviewComposition.Face("Verso", 456L, "https://untrusted.example.test/image.png", List.of(curve));
        var catalog = new LivePreviewService.Catalog(List.of(new LivePreviewService.CatalogImage(123L, saved.imageUrl(), 1),
                new LivePreviewService.CatalogImage(456L, "https://cdn.example.test/back.jpg", 2)), List.of());
        var draft = new LivePreviewComposition(List.of(front, back));
        ownerRule.setVariantRestricted(true);
        ownerRule.setVariantIds(List.of(987L));
        service.saveComposition(owner, 45L, draft, catalog);
        assertThatThrownBy(() -> service.saveComposition(store(8L), 45L, draft, catalog))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        var result = publicController(stores, limits).getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(result.livePreviewFaces()).hasSize(2);
        assertThat(result.livePreviewFaces().getLast().imageUrl()).isEqualTo("https://cdn.example.test/back.jpg");
        assertThat(result.livePreviewFaces().getLast().areas()).containsExactly(curve);
        assertThat(result.withComplements().livePreviewFaces()).isEqualTo(result.livePreviewFaces());
        assertThat(result.withComplements().variantRestricted()).isTrue();
        assertThat(result.withComplements().variantIds()).containsExactly(987L);
        assertThat(result.livePreview().imageUrl()).isEqualTo(saved.imageUrl());
        ownerRule.getFields().getFirst().setFieldType(FieldType.NUMBER);
        var withoutText = publicController(stores, limits).getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(withoutText.livePreview()).isNull();
        assertThat(withoutText.livePreviewFaces()).isEmpty();
        assertThat(withoutText.fields()).hasSize(1);
    }

    @Test
    void persistsOnlyCatalogImagesForEligibleVariantsAndPublishesTheBaseAndOverrides() throws Exception {
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        configureStorefront(stores, limits, owner, ownerRule);
        when(api.getCatalogProduct(owner, 45L)).thenReturn(new ObjectMapper().readTree("""
                {"images":[{"id":123,"src":"https://cdn.example.test/example.jpg"},
                           {"id":456,"src":"https://cdn.example.test/blue.jpg"}],
                 "variants":[{"id":987,"product_id":45},{"id":988,"product_id":45},
                             {"id":989,"product_id":46}]}
                """));
        ownerRule.setVariantRestricted(true);
        ownerRule.setVariantIds(List.of(987L));
        var face = LivePreviewComposition.ofLegacy(saved, "Frente").faces().getFirst();
        var catalog = service.catalog(owner, 45L);
        assertThat(service.eligibleVariants(ownerRule, catalog)).extracting(NuvemshopApiClient.ProductVariant::id)
                .containsExactly(987L);

        var mapping = new LivePreviewComposition.VariantImage(987L, 456L, "https://untrusted.example.test/injected.png");
        service.saveComposition(owner, 45L, withVariantImages(face, List.of(mapping)), catalog);
        String stored = ownerRule.getLivePreviewFacesJson();
        var savedFace = LivePreviewComposition.fromJson(stored).faces().getFirst();
        assertThat(savedFace.variantImages()).containsExactly(
                new LivePreviewComposition.VariantImage(987L, 456L, "https://cdn.example.test/blue.jpg"));
        assertThat(savedFace.forVariant(987L).imageId()).isEqualTo(456L);
        assertThat(savedFace.forVariant(988L).imageId()).isEqualTo(123L);
        var publicFace = publicController(stores, limits).getFields(7L, 45L, "", new MockHttpServletRequest())
                .livePreviewFaces().getFirst();
        assertThat(publicFace.imageUrl()).isEqualTo(saved.imageUrl());
        assertThat(publicFace.variantImages()).extracting(variant -> variant.imageUrl())
                .containsExactly("https://cdn.example.test/blue.jpg");
        assertThat(publicController(stores, limits).getFields(8L, 45L, "", new MockHttpServletRequest())
                .livePreviewFaces()).isEmpty();

        for (var invalid : List.of(List.of(mapping, mapping),
                List.of(new LivePreviewComposition.VariantImage(987L, 555L, null)),
                List.of(new LivePreviewComposition.VariantImage(988L, 456L, null)),
                List.of(new LivePreviewComposition.VariantImage(989L, 456L, null)))) {
            assertThatThrownBy(() -> service.saveComposition(owner, 45L, withVariantImages(face, invalid), catalog))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(ownerRule.getLivePreviewFacesJson()).isEqualTo(stored);
        }

        ownerRule.setVariantIds(List.of(988L));
        var restricted = publicController(stores, limits).getFields(7L, 45L, "", new MockHttpServletRequest())
                .livePreviewFaces().getFirst();
        assertThat(restricted.imageUrl()).isEqualTo(saved.imageUrl());
        assertThat(restricted.variantImages()).isEmpty();
    }

    @Test
    void savesAndReopensFourFacesWithThirtyVariantImagesEach() {
        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        var catalog = variantCatalog("https://cdn.example.test/" + "a".repeat(96) + ".jpg");
        var draft = fourFaces(catalog);

        service.saveComposition(owner, 45L, draft, catalog);

        String stored = service.editorComposition(ownerRule);
        assertThat(stored).hasSizeGreaterThan(16_384);
        var reopened = LivePreviewComposition.fromJson(stored);
        assertThat(reopened.faces()).hasSize(4).allSatisfy(face -> {
            assertThat(face.variantImages()).hasSize(30);
            assertThat(face.forVariant(987L).imageUrl()).isEqualTo(catalog.images().getLast().url());
            assertThat(face.forVariant(500L).imageUrl()).isEqualTo(saved.imageUrl());
        });
        assertThat(LivePreviewPurchases.visibleFaces(ownerRule, Set.of(91L)))
                .hasSize(4);
    }

    @Test
    void acceptsAnOptionOnlyAreaForUltraAndRejectsOtherFieldKinds() {
        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        var field = ownerRule.getFields().getFirst();
        field.setFieldType(FieldType.IMAGE_SELECT);
        field.setImageOptionsJson("""
                [{"id":"12345678-1234-1234-1234-123456789abc","label":"Floral"}]
                """);
        var catalog = variantCatalog(saved.imageUrl());
        var permissions = new LivePreviewComposition.PhotoPermissions(true, false, true, false, true);
        var area = new LivePreviewComposition.Area(91L, 10, 20, 70, 40, null, null, null, null, null, null, permissions);
        var draft = new LivePreviewComposition(List.of(
                new LivePreviewComposition.Face("Frente", 123L, null, List.of(area))));

        assertThatThrownBy(() -> service.saveComposition(owner, 45L, draft, catalog)).isInstanceOf(IllegalArgumentException.class);
        owner.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_ULTRA);
        service.saveComposition(owner, 45L, draft, catalog);
        var reopened = LivePreviewComposition.fromJson(service.editorComposition(ownerRule));
        assertThat(reopened.faces().getFirst().areas()).containsExactly(area);
        assertThat(ownerRule.getLivePreview()).isNull();
        assertThat(LivePreviewPurchases.visibleFaces(ownerRule, Set.of(), Set.of(), Set.of(91L))).hasSize(1);
        assertThat(LivePreviewPurchases.visibleFaces(ownerRule, Set.of(), Set.of(91L))).isEmpty();
        field.setFieldType(FieldType.TEXT);
        assertThatThrownBy(() -> service.saveComposition(owner, 45L, draft, catalog)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsOverflowInUtf8BytesAndPreservesThePreviousModel() {
        when(rules.findWithFieldsByStoreIdAndProductId(7L, 45L)).thenReturn(Optional.of(ownerRule));
        var catalog = variantCatalog("https://cdn.example.test/" + "é".repeat(320) + ".jpg");
        var draft = fourFaces(catalog);
        String previous = LivePreviewComposition.ofLegacy(saved, "Frente").toJson();
        ownerRule.setLivePreviewFacesJson(previous);
        ownerRule.setLivePreview(saved);

        assertThatThrownBy(() -> service.saveComposition(owner, 45L, draft, catalog))
                .isInstanceOf(LivePreviewComposition.SizeExceeded.class);
        assertThat(ownerRule.getLivePreviewFacesJson()).isEqualTo(previous);
        assertThat(ownerRule.getLivePreview()).isEqualTo(saved);
    }

    private LivePreviewService.Catalog variantCatalog(String imageUrl) {
        var variants = LongStream.range(987, 1017)
                .mapToObj(id -> new NuvemshopApiClient.ProductVariant(id, "Variação " + id, "")).toList();
        return new LivePreviewService.Catalog(List.of(new LivePreviewService.CatalogImage(123L, saved.imageUrl(), 1),
                new LivePreviewService.CatalogImage(456L, imageUrl, 2)), variants);
    }

    private LivePreviewComposition fourFaces(LivePreviewService.Catalog catalog) {
        var areas = LivePreviewComposition.ofLegacy(saved, "Frente").faces().getFirst().areas();
        var images = catalog.variants().stream()
                .map(variant -> new LivePreviewComposition.VariantImage(variant.id(), 456L, null)).toList();
        return new LivePreviewComposition(IntStream.rangeClosed(1, 4)
                .mapToObj(i -> new LivePreviewComposition.Face("Face " + i, 123L, null, areas, images)).toList());
    }

    private static LivePreviewComposition withVariantImages(LivePreviewComposition.Face face,
                                                              List<LivePreviewComposition.VariantImage> images) {
        return new LivePreviewComposition(List.of(new LivePreviewComposition.Face(face.name(), face.imageId(),
                face.imageUrl(), face.areas(), images)));
    }

    private PublicPersonalizationController publicController(StoreRepository stores, PlanLimitService limits) {
        var cache = new StorefrontCache(new SimpleMeterRegistry(), Duration.ofMinutes(1), 100);
        return new PublicPersonalizationController(stores, rules, limits, mock(IntegrationLogService.class), cache, features, release.flags());
    }

    private void configureStorefront(StoreRepository stores, PlanLimitService limits, Store store, PersonalizationRule rule) {
        when(stores.findActiveByStoreId(store.getStoreId())).thenReturn(Optional.of(store));
        when(rules.findByStoreIdAndEnabledTrue(store.getStoreId())).thenReturn(List.of(rule));
        when(rules.findWithFieldsByStoreIdAndProductId(store.getStoreId(), 45L)).thenReturn(Optional.of(rule));
        when(limits.storefrontFields(store, rule.getFields())).thenReturn(rule.getFields());
    }

    private static Store store(long id) {
        var store = new Store();
        store.setStoreId(id);
        return store;
    }

    private static PersonalizationRule rule(long storeId, long fieldId) {
        var rule = new PersonalizationRule();
        rule.setStoreId(storeId);
        rule.setProductId(45L);
        var field = new PersonalizationField();
        ReflectionTestUtils.setField(field, "id", fieldId);
        field.setFieldType(FieldType.TEXT);
        field.setLabel("Nome");
        rule.getFields().add(field);
        return rule;
    }
}
