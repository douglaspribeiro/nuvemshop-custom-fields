package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BackofficeOperatorControllerTest {
    private final OperatorAccounts accounts = mock(OperatorAccounts.class);
    private final BackofficeOperatorController controller = new BackofficeOperatorController(accounts, "unit");

    @Test
    void nominalLoginRotatesSessionAndRoutesSupportToItsQueue() throws Exception {
        var support = new Operator(5, "suporte.nominal", Role.SUPPORT, true, 1);
        var request = new MockHttpServletRequest("POST", "/backoffice/login");
        request.setRemoteAddr("192.0.2.5");
        var session = (MockHttpSession) request.getSession();
        session.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        String priorId = session.getId();
        when(accounts.authenticate("suporte.nominal", "synthetic", "192.0.2.5")).thenReturn(support);
        when(accounts.current(5)).thenReturn(support);

        assertThat(controller.login("suporte.nominal", "synthetic", request, new RedirectAttributesModelMap()))
                .isEqualTo("redirect:/backoffice/support");
        assertThat(session.getId()).isNotEqualTo(priorId);
        assertThat(session.getAttribute(BackofficeSessionInterceptor.SESSION_KEY)).isNull();

        var read = new MockHttpServletRequest("GET", "/backoffice/support");
        read.setSession(session);
        read.setAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/backoffice/support");
        assertThat(new BackofficeSessionInterceptor(accounts).preHandle(read, new MockHttpServletResponse(), new Object()))
                .isTrue();
    }

    @Test
    void missingAccountAndWrongSecretUseSameGenericResponse() {
        var request = new MockHttpServletRequest("POST", "/backoffice/login");
        var first = new RedirectAttributesModelMap();
        var second = new RedirectAttributesModelMap();
        assertThat(controller.login("ausente", "synthetic", request, first)).isEqualTo("redirect:/backoffice/login");
        assertThat(controller.login("admin", "admin", request, second)).isEqualTo("redirect:/backoffice/login");
        assertThat(first.getFlashAttributes()).isNotEmpty().isEqualTo(second.getFlashAttributes());
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void logoutClearsOperatorAndRestoresMerchantContext() {
        var admin = new Operator(1, "admin.nominal", Role.ADMIN, true, 1);
        var request = new MockHttpServletRequest("POST", "/backoffice/logout");
        var session = (MockHttpSession) request.getSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 100L);
        BackofficeSessionInterceptor.establish(session, admin, java.time.Instant.now());
        BackofficeSessionInterceptor.enterStoreMode(session, 200L);
        String priorId = session.getId();

        assertThat(controller.logout(admin, request)).isEqualTo("redirect:/backoffice/login");
        assertThat(session.getId()).isNotEqualTo(priorId);
        assertThat(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY)).isNull();
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(100L);
        verify(accounts).audit(1L, "LOGOUT", null, "SUCCESS");
    }
}
