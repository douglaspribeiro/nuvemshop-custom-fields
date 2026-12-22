package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class CashbackOrderWorkerTest {
    private static final String ORDER_URL = "https://api.nuvemshop.com.br/2025-03/991/orders/81"
            + "?fields=id,store_id,status,payment_status,updated_at,paid_at";
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Claim CLAIM = new Claim(1, 991, 2, 81, 3, 1, "claim");
    private final CashbackOrderQueue queue = mock(CashbackOrderQueue.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final RestClient.Builder client = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    private final CashbackOrderWorker worker = new CashbackOrderWorker(queue, oauth, client.build(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void claim() {
        when(queue.claim()).thenReturn(Optional.of(CLAIM));
    }

    @Test
    void refreshesTheCurrentOrderEvenForAnOldNotification() {
        credential();
        server.expect(requestTo(ORDER_URL)).andExpect(header("Authentication", "bearer order-token"))
                .andRespond(withSuccess("""
                        {"id":81,"store_id":"991","status":"open","payment_status":"paid",
                         "updated_at":"2026-12-22T08:45:00-0300","paid_at":"2026-12-22T11:40:00Z"}
                        """, MediaType.APPLICATION_JSON));
        worker.processNext();
        verify(queue).finish(CLAIM, new Snapshot(Instant.parse("2026-12-22T11:45:00Z"), "open", "paid",
                Instant.parse("2026-12-22T11:40:00Z")), null);
        server.verify();
    }

    @Test
    void neverUsesANewGenerationCredentialForAnOldJob() {
        when(queue.credential(CLAIM)).thenReturn(Optional.empty());
        worker.processNext();
        verify(queue).finish(CLAIM, null, new Failure("OLD_INSTALLATION", false, null));
        verifyNoInteractions(oauth);
        server.verify();
    }

    @Test
    void defersAnAlreadyClaimedOrderWhenProvisioningSetsThePause() {
        Instant resume = NOW.plusSeconds(90);
        when(queue.credential(CLAIM)).thenReturn(Optional.of(new Credential("protected", "read_orders", resume)));
        worker.processNext();
        verify(queue).claim();
        verify(queue).credential(CLAIM);
        verify(queue).defer(CLAIM, resume);
        verifyNoMoreInteractions(queue);
        verifyNoInteractions(oauth);
        server.verify();
    }

    @Test
    void refusesResponseForAnotherStore() {
        credential();
        server.expect(requestTo(ORDER_URL)).andRespond(withSuccess("""
                {"id":81,"store_id":992,"status":"open","payment_status":"pending",
                 "updated_at":"2026-12-22T11:45:00Z"}
                """, MediaType.APPLICATION_JSON));
        worker.processNext();
        verify(queue).finish(CLAIM, null, new Failure("INVALID_ORDER", true, null));
        server.verify();
    }

    @Test
    void defersForTheLongerRateLimitAndKeepsProviderMessagesPrivate() {
        credential();
        server.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "15").header("x-rate-limit-reset", "45000").body("private"));
        worker.processNext();
        verify(queue).finish(CLAIM, null, new Failure("RATE_LIMIT", true, NOW.plusSeconds(45)));
        server.verify();
    }

    @Test
    void retriesOrderNotVisibleYetAndParksUnauthorizedCredential() {
        credential();
        server.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        worker.processNext();
        worker.processNext();
        verify(queue).finish(CLAIM, null, new Failure("ORDER_UNAVAILABLE", true, null));
        verify(queue).finish(CLAIM, null, new Failure("ORDER_REJECTED", false, null));
        server.verify();
    }

    @Test
    void acceptsHttpDateAndFallsBackWhenHeadersAreMissingOrInvalid() {
        var date = new HttpHeaders();
        date.set(HttpHeaders.RETRY_AFTER, "Tue, 22 Dec 2026 12:01:00 GMT");
        assertThat(CashbackOrderWorker.providerDelay(NOW, date)).isEqualTo(NOW.plusSeconds(60));
        date.set(HttpHeaders.RETRY_AFTER, "indefinido");
        assertThat(CashbackOrderWorker.providerDelay(NOW, date)).isEqualTo(NOW);
        assertThat(CashbackOrderWorker.providerDelay(NOW, null)).isEqualTo(NOW);
    }

    private void credential() {
        when(queue.credential(CLAIM)).thenReturn(Optional.of(new Credential("protected", "read_orders", NOW)));
        when(oauth.orderCredential(991, "protected")).thenReturn("order-token");
    }
}
