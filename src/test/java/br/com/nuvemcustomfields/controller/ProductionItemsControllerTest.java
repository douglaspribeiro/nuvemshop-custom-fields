package br.com.nuvemcustomfields.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.properties.BackofficeProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.SupportTicketRepository;
import br.com.nuvemcustomfields.service.BuyerUploadService;
import br.com.nuvemcustomfields.service.OrderProductionService;
import br.com.nuvemcustomfields.service.ProductionAccessService;
import br.com.nuvemcustomfields.service.ProductionAccessService.Member;
import br.com.nuvemcustomfields.service.ProductionAccessService.Role;
import br.com.nuvemcustomfields.service.ProductionItemService;
import br.com.nuvemcustomfields.service.ProductionItemService.*;
import br.com.nuvemcustomfields.service.ProductionMediaService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private final ProductionItemsController controller = new ProductionItemsController(access, items, uploads,
            mock(ProductionMediaService.class), mock(Messages.class), mock(BackofficeProperties.class),
            mock(SupportTicketRepository.class), false);
    private final Member operator = new Member("operator-1", 10, "Operador", Role.OPERATOR);

    @Test
    void appSessionCannotReadProductionAndProductionLoginClearsAppAndBackofficeSessions() throws Exception {
        var request = new MockHttpServletRequest();
        var before = request.getSession();
        before.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 10L);
        before.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        var page = new ExtendedModelMap();
        controller.login(before, page);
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

        var admin = new AdminSessionInterceptor(mock(StoreRepository.class));
        for (String url : List.of("/admin/billing", "/admin/products")) {
            request.setRequestURI(url);
            var response = new MockHttpServletResponse();
            assertThat(admin.preHandle(request, response, new Object())).isFalse();
            assertThat(response.getRedirectedUrl()).isEqualTo("/production");
        }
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

        var item = fixture();
        var context = new MockServletContext();
        var exchange = JakartaServletWebApplication.buildApplication(context)
                .buildExchange(new MockHttpServletRequest(context), new MockHttpServletResponse());
        var variables = Map.<String, Object>of(
                "member", operator, "csrf", "test", "window", OrderProductionService.Window.resolve(null, null, LocalDate.now()),
                "filter", new Filter("", "", "", null), "states", State.values(), "priorities", Priority.values(),
                "items", List.of(item), "fileCounts", Map.of(item.key(), 1));
        var pt = new WebContext(exchange, Locale.forLanguageTag("pt-BR"), variables);
        String queue = engine.process("production/queue", pt);
        assertThat(queue).contains("Fila de produção", "Pedido #7", "8580000801", "Arquivos disponíveis: 1")
                .doesNotContain("/admin/billing", "/admin/products", "/production/team");

        var es = new WebContext(exchange, Locale.forLanguageTag("es"), variables);
        es.setVariable("item", item);
        es.setVariable("imagesAvailable", true);
        es.setVariable("files", List.of(new PersonalizedOrderSummary.Upload("recognized", "Arte.png")));
        es.setVariable("history", List.of(new History(6, Instant.parse("2026-11-30T19:00:00Z"), "Rita",
                Operation.UPDATED, item.work(), item.work(), Review.NONE)));
        assertThat(engine.process("production/item", es)).contains("Instrucciones originales", "Descargar composición confirmada",
                "Rita", "&lt;script&gt;María&lt;/script&gt;").doesNotContain("<script>María</script>");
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
