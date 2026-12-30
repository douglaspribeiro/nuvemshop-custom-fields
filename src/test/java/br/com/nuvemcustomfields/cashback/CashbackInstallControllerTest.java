package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class CashbackInstallControllerTest {
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final CashbackInstallController controller =
            new CashbackInstallController(oauth, new CashbackPanelProperties(false, Map.of()));

    @BeforeEach
    void allowTestOrigin() {
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
    }

    @Test
    void opensOfficialAuthorizationWithAnIsolatedSecureCookie() {
        URI authorization = URI.create("https://www.nuvemshop.com.br/apps/721/authorize?state=test");
        when(oauth.begin()).thenReturn(new CashbackOAuth.Attempt(authorization, "browser"));
        var request = request();

        var response = controller.start(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SEE_OTHER);
        assertThat(response.getHeaders().getLocation()).isEqualTo(authorization);
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("__Host-cashback-oauth=browser", "Path=/", "Max-Age=300", "Secure", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Domain=");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void skipsStartAndCallbackWithoutHttpsOrWithHead() {
        var request = callback();
        request.setSecure(false);
        assertThat(controller.start(request).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.callback(request).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        request.setMethod("HEAD");
        request.setSecure(true);
        assertThat(controller.start(request).getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(controller.callback(request).getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        verify(oauth, never()).begin();
        verify(oauth, never()).claim("state", "browser");
        verify(oauth, never()).install("code");
    }

    @Test
    void skipsExchangeOnDuplicateCodeOrErrorFromProvider() {
        var duplicate = callback();
        duplicate.addParameter("code", "second");
        var denied = callback();
        denied.addParameter("error", "access_denied");

        assertThat(controller.callback(duplicate).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.callback(denied).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(oauth, never()).claim("state", "browser");
        verify(oauth, never()).install("code");
    }

    @Test
    void refusesCallbackWhenStateWasNotClaimed() {
        var response = controller.callback(callback());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).isNull();
        verify(oauth, never()).install("code");
    }

    @Test
    void claimsBeforeExchangeAndClearsOnlyTheCashbackCookie() {
        var request = callback();
        when(oauth.claim("state", "browser")).thenReturn(true);

        var response = controller.callback(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).doesNotContain("code", "browser", "state");
        assertThat(response.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .startsWith("__Host-cashback-oauth=").contains("Max-Age=0");
        assertThat(request.getSession(false)).isNull();
        var order = inOrder(oauth);
        order.verify(oauth).claim("state", "browser");
        order.verify(oauth).install("code");
    }

    @Test
    void keepsExchangeFailurePrivateAndRequiresFreshAttempt() {
        var request = callback();
        when(oauth.claim("state", "browser")).thenReturn(true, false);
        doThrow(new CashbackOAuth.ExchangeFailed()).when(oauth).install("code");

        var response = controller.callback(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).doesNotContain("state", "browser", "code");
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        assertThat(controller.callback(request).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(oauth).install("code");
    }

    @Test
    void panelAuthorizationRotatesAnExistingSessionWithoutChangingItsOtherAppIdentity() {
        var request = callback();
        var session = request.getSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 992L);
        String oldId = session.getId();
        var installation = new CashbackOAuth.Installation("721", 991L, 2L);
        when(oauth.claim("state", "browser")).thenReturn(true);
        when(oauth.install("code")).thenReturn(installation);
        var enabled = new CashbackInstallController(oauth, new CashbackPanelProperties(true, Map.of()));

        var response = enabled.callback(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SEE_OTHER);
        assertThat(session.getId()).isNotEqualTo(oldId);
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(992L);
        assertThat(session.getAttribute(CashbackPanelAccess.SESSION_KEY)).isEqualTo(installation);
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create("/cashback/panel"));
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
    }

    private static MockHttpServletRequest request() {
        var request = new MockHttpServletRequest();
        request.setMethod("GET");
        request.setSecure(true);
        request.setServerName("cashback.test");
        request.setServerPort(443);
        return request;
    }

    private static MockHttpServletRequest callback() {
        var request = request();
        request.addParameter("code", "code");
        request.addParameter("state", "state");
        request.setCookies(new Cookie(CashbackInstallController.COOKIE, "browser"));
        return request;
    }
}
