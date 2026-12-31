package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class CashbackWebhookControllerTest {
    private static final UUID ROUTE = UUID.fromString("96836bf5-78a2-41b7-a84f-506a343d2347");
    private static final String SIGNATURE = "a".repeat(64);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final CashbackOrderQueue queue = mock(CashbackOrderQueue.class);
    private final CashbackEntitlements entitlements = mock(CashbackEntitlements.class);
    private final CashbackWebhookController controller =
            new CashbackWebhookController(oauth, queue, entitlements, new ObjectMapper());

    @Test
    void confirmsOnlyAfterDurableAcceptanceAndRetriesOnStorageFailure() throws Exception {
        var body = body("991", "order/paid");
        when(oauth.clientId()).thenReturn("721");
        when(oauth.verifiesWebhook(body, SIGNATURE)).thenReturn(true);
        when(queue.accept(ROUTE, new CashbackPlatform.Signal(
                NuvemshopCashbackOrders.reference("721", 991, 81), "order/paid")))
                .thenThrow(new DataAccessResourceFailureException("unavailable")).thenReturn(true);

        assertThat(controller.receive(ROUTE, request(body, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(controller.receive(ROUTE, request(body, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void refusesMissingDuplicateAndInvalidSignaturesBeforeStorage() throws Exception {
        var body = body("991", "order/updated");
        assertThat(controller.receive(ROUTE, request(body)).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.receive(ROUTE, request(body, SIGNATURE, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.receive(ROUTE, request(body, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(queue);
    }

    @Test
    void refusesWrongOriginAndOversizedPayload() throws Exception {
        var request = request(body("991", "order/updated"), SIGNATURE);
        request.setSecure(false);
        assertThat(controller.receive(ROUTE, request).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.receive(ROUTE, request(new byte[5000], SIGNATURE)).getStatusCode().value())
                .isEqualTo(413);
        verifyNoInteractions(queue);
    }

    @Test
    void refusesUnknownEventAndInvalidIdentifiers() throws Exception {
        var unsupported = body("991", "product/updated");
        var invalid = body("0", "order/updated");
        when(oauth.verifiesWebhook(unsupported, SIGNATURE)).thenReturn(true);
        when(oauth.verifiesWebhook(invalid, SIGNATURE)).thenReturn(true);
        assertThat(controller.receive(ROUTE, request(unsupported, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.receive(ROUTE, request(invalid, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(queue);
    }

    @Test
    void refusesRouteFromAnotherStoreOrGeneration() throws Exception {
        var body = body("992", "order/updated");
        when(oauth.verifiesWebhook(body, SIGNATURE)).thenReturn(true);
        assertThat(controller.receive(ROUTE, request(body, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void uninstallRevokesEntitlementOnlyForThisApp() throws Exception {
        var uninstall = ("{ \"id\": 721, \"store_id\": \"991\", \"event\": \"app/uninstalled\" }")
                .getBytes(StandardCharsets.UTF_8);
        var otherApp = ("{ \"id\": 999, \"store_id\": \"991\", \"event\": \"app/uninstalled\" }")
                .getBytes(StandardCharsets.UTF_8);
        when(oauth.clientId()).thenReturn("721");
        when(oauth.verifiesWebhook(uninstall, SIGNATURE)).thenReturn(true);
        when(oauth.verifiesWebhook(otherApp, SIGNATURE)).thenReturn(true);
        when(entitlements.revokeOnUninstall("721", 991L, ROUTE)).thenReturn(true);
        assertThat(controller.receive(ROUTE, request(otherApp, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.receive(ROUTE, request(uninstall, SIGNATURE)).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        verifyNoInteractions(queue);
    }

    private static byte[] body(String store, String event) {
        return ("{ \"id\": 81, \"store_id\": \"" + store + "\", \"event\": \"" + event + "\" }")
                .getBytes(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequest request(byte[] body, String... signatures) {
        var request = new MockHttpServletRequest();
        request.setSecure(true);
        request.setServerName("cashback.test");
        request.setServerPort(443);
        request.setContent(body);
        for (String signature : signatures) {
            request.addHeader("x-linkedstore-hmac-sha256", signature);
        }
        when(oauth.matchesOrigin(true, "cashback.test", 443)).thenReturn(true);
        when(oauth.clientId()).thenReturn("721");
        return request;
    }
}
