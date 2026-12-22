package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.properties.BackofficeProperties;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class CashbackWebhookOperationsControllerTest {
    private static final CashbackOrderQueue.ReplayReason REASON = CashbackOrderQueue.ReplayReason.PROVIDER_RECOVERED;
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final CashbackOrderQueue queue = mock(CashbackOrderQueue.class);
    private final CashbackWebhookProvisions provisions = mock(CashbackWebhookProvisions.class);
    private final CashbackWebhookOperationsController controller = new CashbackWebhookOperationsController(oauth,
            queue, provisions, new BackofficeProperties("operator", "fixture"));

    @Test
    void requiresBackofficeAndCsrfForScopedReplay() {
        var request = request();
        assertThat(controller.operations(991, 2, request).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.replay(991, 2, 5, "arbitrary", REASON, request).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        request.getSession().setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        assertThat(controller.replay(991, 2, 5, null, REASON, request).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(queue);
        verifyNoInteractions(provisions);
    }

    @Test
    void recordsActorFromAuthenticatedAccountAndKeepsOtherGenerationClosed() {
        var request = request();
        request.getSession().setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        when(queue.operations(991, 2)).thenReturn(Optional.of(new CashbackOrderQueue.Operations("fixture", List.of())));
        var response = controller.operations(991, 2, request);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        String csrf = response.getBody().csrf();
        when(queue.replay(991, 2, 5, "operator", REASON)).thenReturn(true);
        assertThat(controller.replay(991, 2, 5, csrf, REASON, request).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.replay(991, 1, 5, csrf, REASON, request).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        when(provisions.replay(991, 2, "operator", REASON)).thenReturn(true);
        assertThat(controller.replayRegistration(991, 2, csrf, REASON, request).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.replayRegistration(991, 1, csrf, REASON, request).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    private MockHttpServletRequest request() {
        var request = new MockHttpServletRequest();
        request.setSecure(true);
        request.setServerName("cashback.test");
        request.setServerPort(443);
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
        return request;
    }
}
