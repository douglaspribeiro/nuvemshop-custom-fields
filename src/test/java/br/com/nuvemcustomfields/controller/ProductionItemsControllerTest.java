package br.com.nuvemcustomfields.controller;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.BuyerUploadService;
import br.com.nuvemcustomfields.service.LivePreviewArtwork;
import br.com.nuvemcustomfields.service.OrderProductionService;
import br.com.nuvemcustomfields.service.ProductionAccessService;
import br.com.nuvemcustomfields.service.ProductionAccessService.Member;
import br.com.nuvemcustomfields.service.ProductionAccessService.Role;
import br.com.nuvemcustomfields.service.ProductionItemService;
import br.com.nuvemcustomfields.service.ProductionItemExportService;
import br.com.nuvemcustomfields.service.ProductionItemService.*;
import br.com.nuvemcustomfields.service.ProductionMediaService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

class ProductionItemsControllerTest {
    private final ProductionAccessService access = mock(ProductionAccessService.class);
    private final ProductionItemService items = mock(ProductionItemService.class);
    private final BuyerUploadService uploads = mock(BuyerUploadService.class);
    private final ProductionItemExportService exports = mock(ProductionItemExportService.class);
    private final LivePreviewArtwork artwork = mock(LivePreviewArtwork.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final ReleaseFlagFixture release = new ReleaseFlagFixture(ULTRA_PRODUCTION);
    private final ProductionItemsController controller = release.inject(new ProductionItemsController(access, items, uploads,
            mock(ProductionMediaService.class), mock(Messages.class), exports, artwork, stores, true));
    private final Member operator = new Member("operator-1", 10, "Operador", Role.OPERATOR);

    @Test
    void downloadsArtworkOnlyForTheAuthorizedStoreAndLineAndRechecksBeforeWriting() throws Exception {
        var request = new MockHttpServletRequest();
        var page = new ExtendedModelMap();
        controller.login(request.getSession(), page);
        var store = new Store();
        store.setStoreId(10L);
        var authorization = new ProductionAccessService.Access(operator, store);
        when(access.login("code")).thenReturn(authorization);
        when(access.require(operator.id())).thenReturn(authorization);
        controller.login("code", (String) page.get("csrf"), request);

        var key = fixture().key();
        when(artwork.image(10L, key, 2, true)).thenReturn(new byte[]{1, 2});
        release.set(ULTRA_PRODUCTION, false);
        var response = controller.artwork(key.orderId(), key.itemId(), 2, "overlay", true, request);
        assertThat(response.getHeaders().getContentType()).isEqualTo(org.springframework.http.MediaType.IMAGE_PNG);
        assertThat(response.getHeaders().getContentDisposition().getFilename()).isEqualTo("face-2-overlay.png");
        var output = new java.io.ByteArrayOutputStream();
        response.getBody().writeTo(output);
        assertThat(output.toByteArray()).containsExactly(1, 2);

        assertThatThrownBy(() -> controller.artwork(key.orderId(), key.itemId() + 1, 2, "overlay", true, request))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        when(access.require(operator.id())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertForbidden(() -> response.getBody().writeTo(new java.io.ByteArrayOutputStream()));
    }

    @Test
    void productionOperatorLoginClearsAppAndBackofficeSessions() throws Exception {
        var request = new MockHttpServletRequest();
        var before = request.getSession();
        var page = new ExtendedModelMap();
        controller.login(before, page);
        before.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 10L);
        before.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        assertForbidden(() -> controller.queue(null, null, "", "", "", null, request, new ExtendedModelMap()));

        var store = new Store();
        store.setStoreId(10L);
        when(access.login("code")).thenReturn(new ProductionAccessService.Access(operator, store));
        when(access.require(operator.id())).thenReturn(new ProductionAccessService.Access(operator, store));
        assertThat(controller.login("code", (String) page.get("csrf"), request)).isEqualTo("redirect:/production");
        var after = request.getSession(false);
        assertThat(after).isNotSameAs(before);
        assertThat(after.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();
        assertThat(after.getAttribute(BackofficeSessionInterceptor.SESSION_KEY)).isNull();

        var admin = new AdminSessionInterceptor(mock(StoreRepository.class),
                mock(br.com.nuvemcustomfields.service.StoreConnectionService.class));
        for (String url : List.of("/admin/billing", "/admin/products")) {
            request.setRequestURI(url);
            var response = new MockHttpServletResponse();
            assertThat(admin.preHandle(request, response, new Object())).isFalse();
            assertThat(response.getRedirectedUrl()).isEqualTo("/production");
        }
    }

    @Test
    void merchantSessionOpensUltraProductionWithoutAnOperatorCredential() {
        var merchantController = new ReleaseFlagFixture(ULTRA_PRODUCTION).inject(new ProductionItemsController(access, items, uploads,
                mock(ProductionMediaService.class), mock(Messages.class), exports, artwork, stores, false));
        var request = new MockHttpServletRequest();
        var session = request.getSession();
        assertThat(merchantController.login(session, new ExtendedModelMap())).isEqualTo("redirect:/admin/embedded");
        assertForbidden(() -> merchantController.login("code", "csrf", request));
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 10L);
        var store = new Store();
        store.setStoreId(10L);
        store.setPlan(PlanType.PREMIUM_ULTRA);
        when(stores.findActiveByStoreId(10L)).thenReturn(Optional.of(store));
        var model = new ExtendedModelMap();
        assertThat(merchantController.queue(null, null, "", "", "", null, request, model)).isEqualTo("production/queue");
        assertThat(model.get("member")).isNull();
        assertForbidden(() -> merchantController.team(request, new ExtendedModelMap()));
        store.setPlan(PlanType.PREMIUM);
        assertForbidden(() -> merchantController.queue(null, null, "", "", "", null, request, new ExtendedModelMap()));
        verifyNoInteractions(access);
    }

    @Test
    void filesRequireExactAuthorizationAndRevocationInvalidatesTheSession() {
        var request = new MockHttpServletRequest();
        var before = request.getSession();
        var page = new ExtendedModelMap();
        controller.login(before, page);

        var store = new Store();
        store.setStoreId(10L);
        when(access.login("code")).thenReturn(new ProductionAccessService.Access(operator, store));
        when(access.require(operator.id())).thenReturn(new ProductionAccessService.Access(operator, store));
        controller.login("code", (String) page.get("csrf"), request);
        var item = fixture();
        when(items.get(store, item.key())).thenReturn(item);
        when(items.files(store, item)).thenReturn(List.of(new PersonalizedOrderSummary.Upload("known", "Arte")));
        assertThatThrownBy(() -> controller.file(item.key().orderId(), item.key().itemId(), "wrong", request))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(uploads);

        when(access.require(operator.id())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertForbidden(() -> controller.file(item.key().orderId(), item.key().itemId(), "known", request));
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void compositionDownloadRechecksMembershipBeforeStreaming() throws Exception {
        var request = new MockHttpServletRequest();
        var page = new ExtendedModelMap();
        controller.login(request.getSession(), page);
        var store = new Store();
        store.setStoreId(10L);
        var authorization = new ProductionAccessService.Access(operator, store);
        when(access.login("code")).thenReturn(authorization);
        when(access.require(operator.id())).thenReturn(authorization);
        controller.login("code", (String) page.get("csrf"), request);
        var item = fixture();
        String artifact = "composition";
        when(items.get(store, item.key())).thenReturn(item);
        when(items.files(store, item)).thenReturn(List.of(new PersonalizedOrderSummary.Upload(artifact, "composicao.json")));
        when(items.compositionFile(store, item, artifact)).thenReturn("{\"version\":1}");

        var download = controller.file(item.key().orderId(), item.key().itemId(), artifact, request);
        assertThat(download.getHeaders().getContentType()).isEqualTo(org.springframework.http.MediaType.APPLICATION_JSON);
        var output = new java.io.ByteArrayOutputStream();
        download.getBody().writeTo(output);
        assertThat(output.toString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("{\"version\":1}");
        verifyNoInteractions(uploads);

        when(access.require(operator.id())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertForbidden(() -> download.getBody().writeTo(output));
        assertThat(output.toString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("{\"version\":1}");
    }

    @Test
    void exportRequiresProductionSessionAndRechecksRevocationBeforeReturningBytes() throws Exception {
        var request = new MockHttpServletRequest();
        var page = new ExtendedModelMap();
        controller.login(request.getSession(), page);
        String csrf = (String) page.get("csrf");
        LocalDate today = LocalDate.now(OrderProductionService.PRODUCTION_ZONE);
        var item = fixture();
        var selected = List.of("700:8580000801:6");

        assertForbidden(() -> controller.export(today.toString(), today.toString(), "", "", "", null,
                selected, ProductionItemExportService.Format.XLSX, csrf, request));
        verifyNoInteractions(exports);

        var store = new Store();
        store.setStoreId(10L);
        var authorization = new ProductionAccessService.Access(operator, store);
        when(access.login("code")).thenReturn(authorization);
        controller.login("code", csrf, request);
        controller.login(request.getSession(), page);

        String exportCsrf = (String) page.get("csrf");
        var window = OrderProductionService.Window.resolve(today, today, today);
        var filter = new Filter("", "", "", null);
        var selection = new ProductionItemExportService.Selection(10L, window, filter, List.of(item));
        when(exports.select(store, window, filter, Map.of(item.key(), 6L))).thenReturn(selection);
        when(exports.write(store, selection, ProductionItemExportService.Format.LABELS_PREVIEW))
                .thenReturn(new byte[] {1, 2, 3});
        when(access.require(operator.id())).thenReturn(authorization, authorization, authorization)
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));

        var response = controller.export(today.toString(), today.toString(), "", "", "", null,
                selected, ProductionItemExportService.Format.LABELS_PREVIEW, exportCsrf, request);
        assertThat(response.getHeaders().getContentDisposition().isInline()).isTrue();
        assertThat(response.getBody()).containsExactly(1, 2, 3);

        assertForbidden(() -> controller.export(today.toString(), today.toString(), "", "", "", null,
                selected, ProductionItemExportService.Format.LABELS_PREVIEW, exportCsrf, request));
    }

    @Test
    void rendersQueueAndHistoricalFileWithoutExposingSettingsOrUnescapedAnswers() {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.setTemplateEngineMessageSource(source);

        var original = fixture();
        var effective = new Snapshot("7", 5, 42, "Caneca revisada", List.of("Verde"), 3, null,
                original.snapshot().fields(), List.of(), List.of(), "recognized");
        var item = new Item(original.key(), original.createdAt(), original.snapshot(), effective,
                Review.NONE, original.work(), original.revision());
        var context = new MockServletContext();
        var exchange = JakartaServletWebApplication.buildApplication(context)
                .buildExchange(new MockHttpServletRequest(context), new MockHttpServletResponse());
        var variables = Map.<String, Object>of(
                "member", operator, "csrf", "test", "window", OrderProductionService.Window.resolve(null, null, LocalDate.now()),
                "filter", new Filter("", "", "", null), "states", State.values(), "priorities", Priority.values(),
                "items", List.of(item), "fileCounts", Map.of(item.key(), 1));
        var pt = new WebContext(exchange, Locale.forLanguageTag("pt-BR"), variables);
        String queue = engine.process("production/queue", pt);
        assertThat(queue).contains("Fila de produção", "Pedido #7", "8580000801", "Arquivos disponíveis: 1",
                        "formaction=\"/production/export/preview\"", "Caneca revisada", "Variação 42", "Quantidade 3", "Verde")
                .doesNotContain("/admin/billing", "/admin/products", "/production/team", "Quantidade 2", "Azul");

        var es = new WebContext(exchange, Locale.forLanguageTag("es"), variables);
        es.setVariable("item", item);
        es.setVariable("imagesAvailable", true);
        es.setVariable("files", List.of(new PersonalizedOrderSummary.Upload("recognized", "Arte.png")));
        es.setVariable("artwork", List.of(new LivePreviewArtwork.FaceImage(1, 480, 600, true)));
        es.setVariable("history", List.of(new History(6, Instant.parse("2026-11-30T19:00:00Z"), "Rita",
                Operation.UPDATED, item.work(), item.work(), Review.NONE)));
        es.setVariable("quantity", 3L);
        es.setVariable("maxItems", 100);
        es.setVariable("filtered", false);
        assertThat(engine.process("production/export", es)).contains("Exportar ítems de producción",
                "700:8580000801:6", "LABELS_PREVIEW", "formtarget=\"_blank\"", "Caneca revisada", "3 unidades")
                .doesNotContain("/admin/billing", "/admin/products");
        assertThat(engine.process("production/item", es)).contains("Instrucciones originales", "Descargar composición confirmada",
                "Rita", "Azul", "Verde", "&lt;script&gt;María&lt;/script&gt;", "Cara 1 · 480 × 600 px",
                "/production/orders/700/items/8580000801/artwork/1/overlay?download=true")
                .doesNotContain("<script>María</script>");
    }

    private static Item fixture() {
        var snapshot = new Snapshot("7", 5, 20, "Caneca", List.of("Azul"), 2, null,
                List.of(new PersonalizedOrderSummary.Property("Nome", "<script>María</script>", List.of())),
                List.of("recognized"), List.of(new ProductionMediaService.Choice("Capa", "Flores", "image")), "recognized");
        return new Item(new Key(700, 8580000801L), Instant.parse("2026-11-30T19:00:00Z"), snapshot, snapshot,
                Review.NONE, new Work(State.READY, Priority.HIGH, null, ""), 6);
    }

    private static void assertForbidden(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
