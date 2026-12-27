package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackPanelProperties.TestSubscription;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.controller.FeatureAppsMenuModelAdvice;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.restock.RestockAccess;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.Locale;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.springframework.web.servlet.view.RedirectView;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

class CashbackPanelControllerTest {
    private final CashbackPanelAccess access = mock(CashbackPanelAccess.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final CashbackRefundPolicy policies = mock(CashbackRefundPolicy.class);
    private final CashbackOperatorSession operators = mock(CashbackOperatorSession.class);
    private final CashbackManualRestorations restorations = mock(CashbackManualRestorations.class);
    private final CashbackDashboard dashboard = mock(CashbackDashboard.class);
    private final CashbackPanelController controller = new CashbackPanelController(access, stores, oauth, policies, operators, restorations, dashboard);
    private final FeatureAppsMenuModelAdvice menu = new FeatureAppsMenuModelAdvice(
            mock(FeatureAccessProperties.class), mock(RestockAccess.class), access);

    @Test
    void selectorAndDirectRouteUseTheSameInstallationDecisionAndSessionStore() {
        var request = request("/admin");
        var store = new Store();
        store.setStoreId(991L);
        when(access.check(request.getSession(false))).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.installation(991L)).thenReturn(new CashbackOAuth.Installation("721", 991L, 2L));
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        assertThat(menu.cashbackPanelVisible(request)).isTrue();

        request.setRequestURI(CashbackPanelAccess.PATH);
        request.addParameter("storeId", "992");
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, response, model)).isEqualTo("cashback/panel");
        assertThat(model).containsEntry("store", store).containsEntry("newMerchantUi", true)
                .containsEntry("cashbackPanelVisible", true);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void savesOnlyWithTheSessionTokenAndTheAuthorizedStore() {
        var request = request(CashbackPanelAccess.PATH);
        var session = request.getSession(false);
        var store = new Store();
        store.setStoreId(991L);
        var installation = new CashbackOAuth.Installation("721", 991L, 2L);
        when(access.check(session)).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        when(access.installation(991L)).thenReturn(installation);
        when(policies.save(installation, CashbackRefundPolicy.Mode.DEBT)).thenReturn(true);

        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, new MockHttpServletResponse(), model)).isEqualTo("cashback/panel");
        assertThat(controller.savePolicy(request, "wrong", CashbackRefundPolicy.Mode.DEBT).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var csrf = (String) model.get("refundPolicyCsrf");
        assertThat(controller.savePolicy(request, csrf, CashbackRefundPolicy.Mode.DEBT).getStatusCode())
                .isEqualTo(HttpStatus.SEE_OTHER);
        verify(policies).save(installation, CashbackRefundPolicy.Mode.DEBT);
    }

    @Test
    void standaloneRestorationRequiresOriginAndNamedOperatorToken() {
        var request = new MockHttpServletRequest("POST", CashbackPanelAccess.OWN_PATH + "/restoration");
        secure(request);
        var installation = new CashbackOAuth.Installation("721", 991L, 2L);
        var session = request.getSession();
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, installation);
        var command = java.util.UUID.randomUUID();

        assertThat(controller.restore(request, command, "token", 81, "Parcial", "2,50").getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
        when(access.checkOwnSession(session)).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        assertThat(controller.restore(request, command, "token", 81, "Parcial", "2,50").getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var operator = new CashbackPanelAccess.MerchantOperator(installation, "cashback:ana");
        when(operators.authorization(session, installation))
                .thenReturn(new CashbackOperatorSession.Authorization(operator, "token"));
        assertThat(controller.restore(request, command, "wrong", 81, "Parcial", "2,50").getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(restorations);
        when(restorations.restore(operator, 81L, command, "Parcial", new java.math.BigDecimal("2.50")))
                .thenReturn(true);
        assertThat(controller.restore(request, command, "token", 81, "Parcial", "2,50").getHeaders().getLocation())
                .isEqualTo(URI.create("/cashback/panel?restoration=recorded"));
    }

    @ParameterizedTest
    @CsvSource({"DENIED,403,false", "UNAVAILABLE,503,true"})
    void panelDoesNotExposeStoreOrSwitcherOnDenialOrTemporaryError(CashbackPanelAccess.Decision decision,
                                                                  int status, boolean temporary) {
        var request = request("/admin/apps/complements");
        when(access.check(request.getSession(false))).thenReturn(decision);
        assertThat(menu.cashbackPanelVisible(request)).isFalse();

        request.setRequestURI(CashbackPanelAccess.PATH);
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, response, model)).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(model).containsOnlyKeys("cashbackPanelTemporary").containsEntry("cashbackPanelTemporary", temporary);
        verifyNoInteractions(stores);
    }

    @Test
    void oauthOpensTheIndependentPanelInACleanSessionAndRevocationDeniesTheSameSession() {
        var now = Instant.parse("2026-12-22T12:00:00Z");
        var settings = new CashbackPanelProperties(true,
                Map.of(991L, new TestSubscription("721", 2L, now.plusSeconds(60))));
        var registry = new StaticListableBeanFactory(Map.of("cashbackOAuth", oauth));
        var db = mock(JdbcTemplate.class);
        when(db.query(contains("generation = ? AND revoked_at IS NULL"), mapper(), eq("721"), eq(991L), eq(2L)))
                .thenReturn(List.of(true), List.of());
        when(oauth.clientId()).thenReturn("721");
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
        when(oauth.claim("state", "browser")).thenReturn(true);
        when(oauth.install("code")).thenReturn(new CashbackOAuth.Installation("721", 991L, 2L));

        var install = new CashbackInstallController(oauth, settings);
        var panel = new CashbackPanelController(new CashbackPanelAccess(db, registry.getBeanProvider(CashbackOAuth.class),
                settings, Clock.fixed(now, ZoneOffset.UTC)), stores, oauth, policies, operators, restorations, dashboard);
        var callback = new MockHttpServletRequest("GET", "/cashback/oauth/callback");
        secure(callback);
        callback.addParameter("code", "code");
        callback.addParameter("state", "state");
        callback.setCookies(new Cookie(CashbackInstallController.COOKIE, "browser"));
        assertThat(callback.getSession(false)).isNull();
        var redirect = install.callback(callback);
        assertThat(redirect.getStatusCode()).isEqualTo(HttpStatus.SEE_OTHER);
        assertThat(redirect.getHeaders().getLocation()).isEqualTo(URI.create("/cashback/panel"));
        assertThat(callback.getSession().getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();

        var direct = new MockHttpServletRequest("GET", "/cashback/panel");
        secure(direct);
        direct.setSession(callback.getSession());
        direct.addParameter("storeId", "992");
        direct.setServerName("other.test");
        var response = new MockHttpServletResponse();
        assertThat(panel.ownPanel(direct, response, new ExtendedModelMap())).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(403);

        direct.setServerName("cashback.test");
        var model = new ExtendedModelMap();
        assertThat(panel.ownPanel(direct, new MockHttpServletResponse(), model)).isEqualTo("cashback/panel");
        assertThat(model).containsEntry("cashbackStandalone", true).doesNotContainKey("store");
        assertThat(panel.ownPanel(direct, response, new ExtendedModelMap())).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(403);
        verifyNoInteractions(stores);
    }

    @Test
    void widgetUpdateRejectsForgedTokenAndStaleInstallationBeforeWriting() {
        var request = request(CashbackPanelAccess.PATH);
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        var store = new Store();
        store.setStoreId(991L);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        when(access.check(request.getSession())).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.installation(991L)).thenReturn(scope);
        var model = new ExtendedModelMap();
        controller.panel(request, new MockHttpServletResponse(), model);
        var token = model.get("cashbackWidgetCsrf").toString();
        var response = new MockHttpServletResponse();
        var redirect = new RedirectAttributesModelMap();

        assertThat(controller.widget(request, response, new ExtendedModelMap(), redirect, "forged", true))
                .isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(403);

        when(access.installation(991L)).thenReturn(new CashbackOAuth.Installation("721", 991L, 3L));
        assertThat(controller.widget(request, response, new ExtendedModelMap(), redirect, token, true))
                .isEqualTo("cashback/unavailable");
        when(access.installation(991L)).thenReturn(scope);
        when(dashboard.setPaused(scope, true)).thenReturn(true);
        assertThat(controller.widget(request, new MockHttpServletResponse(), new ExtendedModelMap(), redirect, token, true))
                .isInstanceOf(RedirectView.class);
        verify(dashboard).setPaused(scope, true);
        assertThat(redirect.getFlashAttributes().get("cashbackWidgetSaved")).isEqualTo(true);
    }

    @ParameterizedTest
    @CsvSource({"pt-BR,false,Pausar widget,/admin/apps/cashback/widget", "es-AR,true,Reanudar widget,/cashback/panel/widget"})
    void rendersLocalizedDashboardWithKeyboardControlAndStatus(String language, boolean own, String action, String path) {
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
        var context = new WebContext(exchange, Locale.forLanguageTag(language));
        var metrics = new CashbackDashboard.Metrics("BRL", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, 1, 1);
        var start = LocalDateTime.parse("2026-12-01T00:00");
        context.setVariables(Map.of("cashbackStandalone", own, "cashbackWidgetSaved", true, "cashbackWidgetCsrf", "token",
                "cashbackDashboard", new CashbackDashboard.Snapshot(start, start.plusMonths(1), List.of(metrics), 5L, own)));
        assertThat(engine.process("cashback/panel", java.util.Set.of("main"), context))
                .contains(action, path, "role=\"status\"", "aria-describedby=\"cashback-widget-help\"", "BRL 10,00", "10,0%");
    }

    private static MockHttpServletRequest request(String path) {
        var request = new MockHttpServletRequest("GET", path);
        request.setSession(CashbackPanelAccessTest.merchant(991L));
        return request;
    }

    private static void secure(MockHttpServletRequest request) {
        request.setSecure(true);
        request.setServerName("cashback.test");
        request.setServerPort(443);
    }

    private static RowMapper<Object> mapper() {
        return any();
    }
}
