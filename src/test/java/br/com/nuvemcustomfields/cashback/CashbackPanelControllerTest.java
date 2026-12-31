package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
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
    private final CashbackDashboard dashboard = mock(CashbackDashboard.class);
    private final CashbackRules rules = mock(CashbackRules.class);
    private final CashbackWallet wallet = mock(CashbackWallet.class);
    private final CashbackOperatorSession operators = CashbackOperatorSessionTest.sessionsAt(CashbackOperatorSessionTest.NOW);
    private final CashbackCustomization customization = mock(CashbackCustomization.class);
    private final CashbackEarnOnRedemptionPolicy earnOnRedemption = mock(CashbackEarnOnRedemptionPolicy.class);
    private final CashbackPanelController controller =
            new CashbackPanelController(access, stores, oauth, policies, operators, dashboard, rules,
                    wallet, customization, earnOnRedemption);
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
    void savesEarnOnRedemptionOnlyWithTheSessionTokenAndTheAuthorizedStore() {
        var request = request(CashbackPanelAccess.PATH);
        var session = request.getSession(false);
        var store = new Store();
        store.setStoreId(991L);
        var installation = new CashbackOAuth.Installation("721", 991L, 2L);
        when(access.check(session)).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        when(access.installation(991L)).thenReturn(installation);
        when(earnOnRedemption.current(installation)).thenReturn(true);
        when(earnOnRedemption.save(installation, false)).thenReturn(true);

        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, new MockHttpServletResponse(), model)).isEqualTo("cashback/panel");
        assertThat(model).containsEntry("earnOnRedemption", true)
                .containsEntry("earnOnRedemptionPath", CashbackPanelAccess.PATH + "/earn-on-redemption");
        assertThat(controller.saveEarnOnRedemption(request, "wrong", false).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var csrf = (String) model.get("refundPolicyCsrf");
        assertThat(controller.saveEarnOnRedemption(request, csrf, false).getStatusCode())
                .isEqualTo(HttpStatus.SEE_OTHER);
        verify(earnOnRedemption).save(installation, false);
    }

    @ParameterizedTest
    @CsvSource({CashbackPanelAccess.PATH, CashbackPanelAccess.OWN_PATH})
    void formerManualRestorationRouteIsNoLongerAvailable(String path) throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post(path + "/restoration")).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @CsvSource({"DENIED,403,false,false", "UNAVAILABLE,503,true,false", "PAYWALL,403,false,true"})
    void panelDoesNotExposeStoreOrSwitcherOnDenialOrTemporaryError(CashbackPanelAccess.Decision decision,
                                                                  int status, boolean temporary, boolean paywall) {
        var request = request("/admin/apps/complements");
        when(access.check(request.getSession(false))).thenReturn(decision);
        // Paywall aparece no menu para a loja instalada descobrir a oferta.
        assertThat(menu.cashbackPanelVisible(request)).isEqualTo(paywall);

        request.setRequestURI(CashbackPanelAccess.PATH);
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, response, model)).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(model).containsOnlyKeys("cashbackPanelTemporary", "cashbackPanelPaywall")
                .containsEntry("cashbackPanelTemporary", temporary)
                .containsEntry("cashbackPanelPaywall", paywall);
        verifyNoInteractions(stores);
    }

    @Test
    void oauthOpensTheIndependentPanelInACleanSessionAndRevocationDeniesTheSameSession() {
        var now = Instant.parse("2026-12-22T12:00:00Z");
        var settings = new CashbackPanelProperties(true);
        var registry = new StaticListableBeanFactory(Map.of("cashbackOAuth", oauth));
        var db = mock(JdbcTemplate.class);
        var entitlements = mock(CashbackEntitlements.class);
        when(entitlements.allows("721", 991L, now)).thenReturn(true);
        when(db.query(contains("FROM cashback_installations"), mapper(), eq("721"), eq(991L)))
                .thenReturn(List.of(new CashbackOAuth.Installation("721", 991L, 2L)), List.of());
        when(oauth.clientId()).thenReturn("721");
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
        when(oauth.claim("state", "browser")).thenReturn(true);
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        when(oauth.install("code")).thenReturn(scope);
        var store = new Store();
        store.setStoreCurrency("MXN");
        when(stores.findActiveByStoreId(scope.storeId())).thenReturn(Optional.of(store));
        when(rules.current(scope)).thenReturn(Optional.empty());

        var install = new CashbackInstallController(oauth, settings);
        var panel = new CashbackPanelController(new CashbackPanelAccess(db, registry.getBeanProvider(CashbackOAuth.class),
                settings, entitlements, Clock.fixed(now, ZoneOffset.UTC)), stores, oauth, policies, operators,
                dashboard, rules, wallet, customization, earnOnRedemption);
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
        direct.addPreferredLocale(Locale.forLanguageTag("es-MX"));
        direct.setSession(callback.getSession());
        direct.addParameter("storeId", "992");
        direct.setServerName("other.test");
        var response = new MockHttpServletResponse();
        assertThat(panel.ownPanel(direct, response, new ExtendedModelMap())).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(403);
        verifyNoInteractions(stores);

        direct.setServerName("cashback.test");
        var model = new ExtendedModelMap();
        assertThat(panel.ownPanel(direct, new MockHttpServletResponse(), model)).isEqualTo("cashback/panel");
        assertThat(model).containsEntry("cashbackStandalone", true).containsEntry("cashbackRule", null)
                .containsEntry("cashbackPreviewCurrency", "MXN").doesNotContainKey("store");
        assertThat(panel.ownPanel(direct, response, new ExtendedModelMap())).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(403);
        verify(stores).findActiveByStoreId(scope.storeId());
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

    @Test
    void validatesManagementCsrfAndRequiresAdjustmentPermissionAtThePostRoute() {
        var request = request(CashbackPanelAccess.PATH + "/manage");
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        when(access.check(request.getSession())).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.installation(991L)).thenReturn(scope);
        var store = new Store();
        store.setStoreId(991L);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        var model = new ExtendedModelMap();
        controller.panel(request, new MockHttpServletResponse(), model);
        var csrf = model.get("cashbackWidgetCsrf").toString();
        var form = new CashbackPanelController.ManagementForm(null, "BRL", "5,25", "10,00", 3, 30,
                "25", 0L, null, null, null, null);
        var redirect = new RedirectAttributesModelMap();
        var denied = new MockHttpServletResponse();
        controller.manage(request, denied, new ExtendedModelMap(), redirect, "forged", "rules", form);
        assertThat(denied.getStatus()).isEqualTo(403);
        controller.manage(request, denied, new ExtendedModelMap(), redirect, csrf, "adjust", form);
        assertThat(denied.getStatus()).isEqualTo(403);
        verifyNoInteractions(wallet);
        verify(rules, org.mockito.Mockito.never()).addVersion(any(), any(), any());

        var view = (RedirectView) controller.manage(request, new MockHttpServletResponse(), new ExtendedModelMap(),
                redirect, csrf, "rules", form);
        assertThat(view.getUrl()).isEqualTo(CashbackPanelAccess.PATH);
        verify(rules).addVersion(scope, form.settings(), 0L);
        assertThat(form.settings().earnPercent()).isEqualByComparingTo("5.25");
    }

    @ParameterizedTest
    @CsvSource({
        "0,25,false", "0.9999,25,false", "20.0001,25,false", "21,25,false",
        "5,50.0001,false", "5,51,false", "1,0,true", "20,50,true"
    })
    void enforcesApprovedProgramLimitsWhenPublishingRules(String earn, String cap, boolean allowed) {
        var request = request(CashbackPanelAccess.PATH + "/manage");
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        when(access.check(request.getSession())).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.installation(991L)).thenReturn(scope);
        var store = new Store();
        store.setStoreId(991L);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        var model = new ExtendedModelMap();
        controller.panel(request, new MockHttpServletResponse(), model);
        var csrf = model.get("cashbackWidgetCsrf").toString();
        var form = new CashbackPanelController.ManagementForm(null, "BRL", earn, "10", 3, 30,
                cap, 0L, null, null, null, null);
        var response = new MockHttpServletResponse();
        var redirect = new RedirectAttributesModelMap();

        var result = controller.manage(request, response, model, redirect, csrf, "rules", form);

        if (allowed) {
            assertThat(result).isInstanceOf(RedirectView.class);
            verify(rules).addVersion(scope, form.settings(), 0L);
        } else {
            assertThat(result).isEqualTo("cashback/panel");
            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(model).containsEntry("cashbackManagementError", "cashback.manage.invalid.rules");
            verify(rules, org.mockito.Mockito.never()).addVersion(any(), any(), any());
        }
    }

    @ParameterizedTest
    @CsvSource({"false", "true"})
    void adjustmentRequiresAnIndividualPrincipalBoundToTheInstallationOnEitherRoute(boolean own) {
        String path = own ? CashbackPanelAccess.OWN_PATH : CashbackPanelAccess.PATH;
        var request = request(path);
        var session = request.getSession();
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        secure(request);
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, scope);
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
        when(access.checkOwnSession(session)).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.check(session)).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.installation(991L)).thenReturn(scope);
        when(access.canAdjust(scope)).thenReturn(true);
        var store = new Store();
        store.setStoreId(991L);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));

        var model = new ExtendedModelMap();
        if (own) {
            controller.ownPanel(request, new MockHttpServletResponse(), model);
        } else {
            controller.panel(request, new MockHttpServletResponse(), model);
        }
        assertThat(model).containsEntry("cashbackAdjustmentNeedsOperator", true)
                .containsEntry("cashbackOperatorLoginAvailable", true)
                .doesNotContainKey("cashbackAdjustmentRef");
        var csrf = model.get("cashbackWidgetCsrf").toString();
        var ref = java.util.UUID.randomUUID();
        var form = new CashbackPanelController.ManagementForm(null, null, null, null, null, null,
                null, null, "81", ref.toString(), "-10", "Correção");
        var redirect = new RedirectAttributesModelMap();

        request.setRequestURI(path + "/manage");
        request.addParameter("operatorId", "ana");
        request.setUserPrincipal(new MerchantOperator(scope, "cashback:ana"));
        var denied = new MockHttpServletResponse();
        controller.manage(request, denied, new ExtendedModelMap(), redirect, csrf, "adjust", form);
        assertThat(denied.getStatus()).isEqualTo(403);
        verifyNoInteractions(wallet);

        String previousFormToken = null;
        for (String name : List.of("ana", "luis")) {
            request.setParameter("operatorId", name);
            request.setParameter("operatorKey", CashbackOperatorSessionTest.key(name));
            assertThat(controller.manage(request, new MockHttpServletResponse(), new ExtendedModelMap(), redirect,
                    csrf, "operator-login", form)).isInstanceOf(RedirectView.class);

            var current = new ExtendedModelMap();
            if (own) {
                controller.ownPanel(request, new MockHttpServletResponse(), current);
            } else {
                controller.panel(request, new MockHttpServletResponse(), current);
            }
            String newCsrf = current.get("cashbackWidgetCsrf").toString();
            assertThat(newCsrf).isNotEqualTo(csrf);
            if (previousFormToken != null) {
                request.setParameter("operatorFormToken", previousFormToken);
                var stale = new MockHttpServletResponse();
                controller.manage(request, stale, new ExtendedModelMap(), redirect, newCsrf, "adjust", form);
                assertThat(stale.getStatus()).isEqualTo(403);
            }
            csrf = newCsrf;
            previousFormToken = current.get("cashbackOperatorFormToken").toString();
            request.setParameter("operatorFormToken", previousFormToken);
            assertThat(controller.manage(request, new MockHttpServletResponse(), new ExtendedModelMap(), redirect,
                    csrf, "adjust", form)).isInstanceOf(RedirectView.class);
            verify(wallet).adjust(scope, new MerchantOperator(scope, "cashback:" + name),
                    81L, ref, new BigDecimal("-10"), "Correção");
        }

        controller.manage(request, new MockHttpServletResponse(), new ExtendedModelMap(), redirect,
                csrf, "operator-logout", form);
        assertThat(operators.authorization(session, scope)).isNull();
    }

    @Test
    void onlyAuthorizedInstallationCanSaveColorAndPreparedNotifications() {
        var request = request(CashbackPanelAccess.PATH + "/manage");
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        var store = new Store();
        store.setStoreId(991L);
        when(access.check(request.getSession())).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(access.installation(991L)).thenReturn(scope);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        var model = new ExtendedModelMap();
        controller.panel(request, new MockHttpServletResponse(), model);
        var csrf = model.get("cashbackWidgetCsrf").toString();
        var redirect = new RedirectAttributesModelMap();
        request.addParameter("widgetColor", "#227744");
        request.addParameter("storeId", "992");
        var denied = new MockHttpServletResponse();
        controller.manage(request, denied, new ExtendedModelMap(), redirect, "incorrect", "appearance", null);
        assertThat(denied.getStatus()).isEqualTo(403);
        verify(customization, org.mockito.Mockito.never()).saveColor(any(), any());

        assertThat(controller.manage(request, new MockHttpServletResponse(), new ExtendedModelMap(),
                redirect, csrf, "appearance", null)).isInstanceOf(RedirectView.class);
        verify(customization).saveColor(scope, "#227744");
        request.addParameter("trigger", "PENDING");
        request.addParameter("language", "es");
        request.addParameter("subject", "Tu saldo");
        request.addParameter("body", "{{saldo}} {{moeda}}");
        request.addParameter("selected", "true");
        assertThat(controller.manage(request, new MockHttpServletResponse(), new ExtendedModelMap(),
                redirect, csrf, "notification", null)).isInstanceOf(RedirectView.class);
        verify(customization).saveTemplate(scope, new CashbackCustomization.Template(CashbackCustomization.Trigger.PENDING,
                "es", true, "Tu saldo", "{{saldo}} {{moeda}}"));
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
        var scope = new CashbackOAuth.Installation("721", 991L, 2L);
        var form = new CashbackPanelController.ManagementForm(null, "BRL", "5", "10", 3, 30,
                "25", 0L, null, null, null, null);
        var metrics = new CashbackDashboard.Metrics("BRL", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, 1, 1);
        var start = LocalDateTime.parse("2026-12-01T00:00");
        context.setVariables(Map.of("cashbackStandalone", own, "cashbackWidgetSaved", true, "cashbackWidgetCsrf", "token",
                "cashbackDashboard", new CashbackDashboard.Snapshot(start, start.plusMonths(1), List.of(metrics), 5L, own),
                "cashbackRule", new CashbackRules.Version(scope, 1L, start.toInstant(ZoneOffset.UTC),
                        CashbackRules.Policy.NET_MERCHANDISE_NO_CASHBACK, form.settings()),
                "cashbackCustomization", new CashbackCustomization.Preferences("#ABCDE1", List.of()),
                "cashbackWallet", List.of(new CashbackWallet.Balance("BRL", BigDecimal.ONE,
                        BigDecimal.TEN, BigDecimal.ZERO, start.plusDays(3))),
                "cashbackAdjustmentRef", "adjustment-ref"));
        context.setVariable("cashbackPreviewCurrency", own ? "MXN" : "BRL");
        context.setVariable("earnOnRedemption", true);
        context.setVariable("earnOnRedemptionPath", path + "/earn-on-redemption");
        assertThat(engine.process("cashback/panel", java.util.Set.of("main"), context))
                .contains(action, path, "role=\"status\"", "aria-describedby=\"cashback-widget-help\"", "BRL 10,00", "10,0%", "name=\"expectedVersion\" value=\"1\"",
                        "name=\"currency\" type=\"text\"", "BRL", "04/12/2026 00:00 UTC", "adjustment-ref", "#ABCDE1", "{{data_liberacao}}", "cashback-payment", "cashback-help")
                .contains(own ? "/cashback/panel/manage" : "/admin/apps/cashback/manage")
                .contains(own ? "data-currency=\"MXN\"" : "data-currency=\"BRL\"")
                .contains(own ? "El cashback usado se devuelve automáticamente" : "O cashback utilizado volta automaticamente")
                .doesNotContain(own ? "/cashback/panel/restoration" : "/admin/apps/cashback/restoration")
                .contains(own ? "Ejemplo genérico, sin la moneda de la tienda." : "Exemplo genérico, sem a moeda da loja.")
                .contains(own ? "¿Un pedido pagado con cashback genera nuevo cashback?"
                        : "Pedido pago com cashback gera novo cashback?",
                        own ? "Sí, genera nuevo cashback" : "Sim, gera novo cashback",
                        path + "/earn-on-redemption");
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
