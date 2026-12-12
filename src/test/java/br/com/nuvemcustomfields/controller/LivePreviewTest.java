package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.IntegrationLogService;
import br.com.nuvemcustomfields.service.LivePreviewAccess;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    private final LivePreviewAccess access = new LivePreviewAccess(features, true);
    private final LivePreviewService service = new LivePreviewService(access, rules, api);
    private final Store owner = store(7L);
    private final PersonalizationRule ownerRule = rule(7L, 91L);
    private final LivePreview saved = new LivePreview(123L, "https://cdn.example.test/example.jpg", 91L, 10, 20, 70, 40);

    @Test
    void grantRequiresHomologationAndActiveInstallation() {
        assertThat(new LivePreviewService(new LivePreviewAccess(features, false), rules, api).available(owner)).isFalse();
        assertThat(service.available(owner)).isTrue();
        assertThat(service.available(store(8L))).isFalse();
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
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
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
        ownerRule.getFields().getFirst().setLabel("Texto <b>da loja</b>");
        var html = engine.process("admin/live-preview", context);
        assertThat(html).contains("action=\"/admin/products/45/live-preview\"", "value=\"test-operation-token\"",
                "Texto &lt;b&gt;da loja&lt;/b&gt;",
                locale.startsWith("pt") ? "Selecione uma imagem deste produto" : "Elegí una imagen de este producto");
    }

    @Test
    void storefrontPreviewIsScopedToInstallationAndKeepsNormalFields() throws Exception {
        var anotherStore = store(8L);
        var anotherRule = rule(8L, 91L);
        ownerRule.setLivePreview(saved);
        anotherRule.setLivePreview(new LivePreview(456L, "https://cdn.example.test/other.jpg", 91L, 10, 20, 70, 40));
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        configureStorefront(stores, limits, owner, ownerRule);
        configureStorefront(stores, limits, anotherStore, anotherRule);
        var controller = publicController(stores, limits);

        var visible = controller.getFields(7L, 45L, "", new MockHttpServletRequest());
        assertThat(visible.livePreview().imageUrl()).isEqualTo(saved.imageUrl());
        assertThat(visible.withComplements().livePreview()).isEqualTo(visible.livePreview());
        var hidden = controller.getFields(8L, 45L, "", new MockHttpServletRequest());
        assertThat(hidden.enabled()).isTrue();
        assertThat(hidden.fields()).isEqualTo(visible.fields());
        assertThat(hidden.livePreview()).isNull();
        assertThat(new ObjectMapper().writeValueAsString(hidden)).doesNotContain("livePreview");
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

    private PublicPersonalizationController publicController(StoreRepository stores, PlanLimitService limits) {
        var cache = new StorefrontCache(new SimpleMeterRegistry(), Duration.ofMinutes(1), 100);
        return new PublicPersonalizationController(stores, rules, limits, mock(IntegrationLogService.class), cache, features, access);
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
