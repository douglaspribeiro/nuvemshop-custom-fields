package br.com.nuvemcustomfields.config;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BackofficeOperatorSessionTest {
    private static final Operator ADMIN = new Operator(1, "admin.nominal", Role.ADMIN, true, 2);
    private static final Operator SUPPORT = new Operator(2, "suporte.nominal", Role.SUPPORT, true, 1);
    private final OperatorAccounts accounts = mock(OperatorAccounts.class);
    private final BackofficeSessionInterceptor guard = new BackofficeSessionInterceptor(accounts);

    @Test
    void rejectsSharedLoginButLeavesLegitimateMerchantContext() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 11L);
        var denied = new MockHttpServletResponse();

        assertThat(guard.preHandle(request("GET", "/backoffice", session), denied, handler())).isFalse();
        assertThat(denied.getRedirectedUrl()).isEqualTo("/backoffice/login");
        assertThat(guard.preHandle(request("GET", "/admin/products", session),
                new MockHttpServletResponse(), handler())).isTrue();
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(11L);
    }

    @Test
    void supportCanReadOnlyAllowlistedRoutesAndLogout() throws Exception {
        when(accounts.current(SUPPORT.id())).thenReturn(SUPPORT);
        var session = session(SUPPORT);
        assertThat(guard.preHandle(request("GET", "/backoffice/support", session),
                new MockHttpServletResponse(), handler())).isTrue();
        assertThat(guard.preHandle(request("HEAD", "/backoffice/support/{ticketId}/attachments/{attachmentId}", session),
                new MockHttpServletResponse(), handler())).isTrue();
        for (String route : new String[]{"/backoffice/operators", "/backoffice/reports/chargeback-evidence",
                "/backoffice/finance/export.csv", "/backoffice/stores/{storeId}/enter", "/backoffice/support/export.csv"}) {
            var denied = new MockHttpServletResponse();
            assertThat(guard.preHandle(request("GET", route, session), denied, handler())).isFalse();
            assertThat(denied.getStatus()).isEqualTo(403);
        }
        var write = request("POST", "/backoffice/support/{ticketId}/messages", session);
        write.addHeader("Origin", "http://localhost");
        assertThat(guard.preHandle(write, new MockHttpServletResponse(), handler())).isFalse();

        var logout = request("POST", "/backoffice/logout", session);
        logout.addHeader("Origin", "http://localhost");
        assertThat(guard.preHandle(logout, new MockHttpServletResponse(), handler())).isTrue();
    }

    @Test
    void deniesCrossOriginWritesIncludingLoginAndStoreMode() throws Exception {
        when(accounts.current(ADMIN.id())).thenReturn(ADMIN);
        var session = session(ADMIN);
        var login = request("POST", "/backoffice/login", new MockHttpSession());
        login.addHeader("Origin", "null");
        assertThat(guard.preHandle(login, new MockHttpServletResponse(), handler())).isFalse();

        BackofficeSessionInterceptor.enterStoreMode(session, 20L);
        var write = request("POST", "/admin/products/{productId}/fields", session);
        write.addHeader("Origin", "http://localhost.example");
        assertThat(guard.preHandle(write, new MockHttpServletResponse(), handler())).isFalse();
        var sameOrigin = request("POST", "/admin/products/{productId}/fields", session);
        sameOrigin.addHeader("Referer", "http://localhost/admin/products/10");
        assertThat(guard.preHandle(sameOrigin, new MockHttpServletResponse(), handler())).isTrue();
    }

    @Test
    void revocationOnSecondInstanceRemovesDerivedStoreButRestoresPriorMerchant() throws Exception {
        var session = session(ADMIN);
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 11L);
        BackofficeSessionInterceptor.enterStoreMode(session, 20L);
        var anotherInstance = new BackofficeSessionInterceptor(accounts);
        when(accounts.current(ADMIN.id())).thenReturn(new Operator(1, ADMIN.username(), Role.ADMIN, true, 3));
        var denied = new MockHttpServletResponse();

        assertThat(anotherInstance.preHandle(request("GET", "/admin/products", session), denied, handler())).isFalse();
        assertThat(denied.getRedirectedUrl()).isEqualTo("/admin/embedded");
        assertThat(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY)).isNull();
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(11L);
        assertThat(anotherInstance.preHandle(request("GET", "/admin/products", session),
                new MockHttpServletResponse(), handler())).isTrue();
    }

    @Test
    void requiresRecentActivityAndAllowsIndependentOAuthEntryAfterLegacyMode() throws Exception {
        var expired = new MockHttpSession();
        BackofficeSessionInterceptor.establish(expired, ADMIN, Instant.now().minus(31, ChronoUnit.MINUTES));
        assertThat(guard.preHandle(request("GET", "/backoffice", expired),
                new MockHttpServletResponse(), handler())).isFalse();

        var legacy = new MockHttpSession();
        legacy.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        legacy.setAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY, true);
        legacy.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 20L);
        assertThat(guard.preHandle(request("GET", "/oauth/callback", legacy),
                new MockHttpServletResponse(), handler())).isTrue();
        assertThat(legacy.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();
    }

    @Test
    void expiredStoreModeLetsNexoOpenTabValidateItsOwnRequest() throws Exception {
        var session = new MockHttpSession();
        BackofficeSessionInterceptor.establish(session, ADMIN, Instant.now().minus(31, ChronoUnit.MINUTES));
        BackofficeSessionInterceptor.enterStoreMode(session, 20L);
        var response = new MockHttpServletResponse();

        assertThat(guard.preHandle(request("POST", "/admin/nexo/open-tab", session), response, handler())).isTrue();
        assertThat(response.getRedirectedUrl()).isNull();
        assertThat(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY)).isNull();
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();
    }

    @Test
    void revokedOperatorLetsNexoOpenTabProceedWithPriorMerchantContext() throws Exception {
        var session = session(ADMIN);
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 11L);
        BackofficeSessionInterceptor.enterStoreMode(session, 20L);
        when(accounts.current(ADMIN.id())).thenReturn(new Operator(1, ADMIN.username(), Role.ADMIN, false, 3));
        var response = new MockHttpServletResponse();

        assertThat(guard.preHandle(request("POST", "/admin/nexo/open-tab", session), response, handler())).isTrue();
        assertThat(response.getRedirectedUrl()).isNull();
        assertThat(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY)).isNull();
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(11L);
    }

    @Test
    void recordsReadOutcomeAgainstTicketWithoutUrlOrQuery() throws Exception {
        when(accounts.current(SUPPORT.id())).thenReturn(SUPPORT);
        var request = request("GET", "/backoffice/support/{ticketId}", session(SUPPORT));
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("ticketId", "431"));
        request.setQueryString("token=synthetic");
        var response = new MockHttpServletResponse();
        assertThat(guard.preHandle(request, response, handler())).isTrue();
        response.setStatus(404);
        guard.afterCompletion(request, response, handler(), null);

        verify(accounts).audit(SUPPORT.id(), "GET BackofficeOperatorSessionTest.endpoint", "ticket:431", "REJECTED");
    }

    private static MockHttpSession session(Operator operator) {
        var session = new MockHttpSession();
        BackofficeSessionInterceptor.establish(session, operator, Instant.now());
        return session;
    }

    private static MockHttpServletRequest request(String method, String route, MockHttpSession session) {
        var request = new MockHttpServletRequest(method, route);
        request.setSession(session);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, route);
        return request;
    }

    private HandlerMethod handler() throws NoSuchMethodException {
        return new HandlerMethod(this, getClass().getDeclaredMethod("endpoint"));
    }

    public void endpoint() {}
}
