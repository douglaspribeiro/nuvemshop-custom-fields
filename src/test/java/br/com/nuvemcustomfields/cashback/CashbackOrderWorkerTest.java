package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Merchandise;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class CashbackOrderWorkerTest {
    private static final String ORDER_URL = "https://api.nuvemshop.com.br/2025-03/991/orders/81"
            + "?fields=id,store_id,status,payment_status,updated_at,paid_at";
    private static final String CREDIT_URL = ORDER_URL
            + ",customer,currency,products,subtotal,total,total_paid_by_customer,total_paid_by_customer_including_fees,"
            + "shipping_cost_customer,discount,discount_gateway,discount_coupon,coupon_id,coupon,promotional_discount";
    private static final String REFUND_URL = "https://api.nuvemshop.com.br/2025-03/991/orders/81/history/values";
    private static final String PAID_ORDER = """
            {"id":81,"store_id":"991","status":"open","payment_status":"paid",
             "updated_at":"2026-12-22T08:45:00-0300","paid_at":"2026-12-22T11:40:00Z",
             "customer":{"id":321,"name":"internal fixture"},"currency":"BRL",
             "products":[{"price":"50.00","quantity":2,"name":"synthetic"}],
             "subtotal":"100.00","total":"105.00","total_paid_by_customer":"105.00",
             "total_paid_by_customer_including_fees":"110.00","shipping_cost_customer":"15.00",
             "discount":"10.00","discount_gateway":"10.00","discount_coupon":"0.00","coupon_id":null,"coupon":[],
             "promotional_discount":{"total_discount_amount":"0.00","contents":[],"promotions_applied":[]}}
            """;
    private static final Snapshot PAID = new Snapshot(Instant.parse("2026-12-22T11:45:00Z"), "open", "paid",
            Instant.parse("2026-12-22T11:40:00Z"));
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Claim CLAIM = new Claim(1, 991, 2, 81, 3, 1, "claim");
    private final CashbackOrderQueue queue = mock(CashbackOrderQueue.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final RestClient.Builder client = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    private final RestClient api = client.build();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final CashbackOrderWorker worker = new CashbackOrderWorker(queue,
            new NuvemshopCashbackOrders(oauth, api, clock), clock, false);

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
    void readsPaidMerchandiseAndPassesOnlyNormalizedEvidenceToTheQueue() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andExpect(header("Authentication", "bearer order-token"))
                .andRespond(withSuccess(PAID_ORDER, MediaType.APPLICATION_JSON));

        creditWorker().processNext();

        var capture = ArgumentCaptor.forClass(Evidence.class);
        verify(queue).finish(eq(CLAIM), eq(PAID), eq(null), capture.capture());
        var evidence = (Merchandise) capture.getValue();
        assertThat(evidence.customerId()).isEqualTo(321);
        assertThat(evidence.amounts().productBase()).isEqualTo(new BigDecimal("90.00"));
        assertThat(evidence.amounts().shipping()).isEqualTo(new BigDecimal("15.00"));
        assertThat(evidence.amounts().interest()).isEqualTo(new BigDecimal("5.00"));
        server.verify();
    }

    @Test
    void rejectsAnUnexplainedSurplusEvenWhenTheTransactionAlsoReportsFees() {
        credential();
        String unreconciled = PAID_ORDER.replace("\"105.00\"", "\"200.00\"");
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                unreconciled.replace("\"110.00\"", "\"200.00\""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                unreconciled.replace("\"110.00\"", "\"205.00\""), MediaType.APPLICATION_JSON));

        var enabled = creditWorker();
        enabled.processNext();
        enabled.processNext();

        verify(queue, times(2)).finish(CLAIM, PAID, null, Review.CREDIT_AMOUNTS_UNRECONCILED);
        server.verify();
    }

    @Test
    void observesPendingOrdersBeforeAssessingMerchandise() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess("""
                {"id":81,"store_id":"991","status":"open","payment_status":"pending",
                 "updated_at":"2026-12-22T08:45:00-0300"}
                """, MediaType.APPLICATION_JSON));

        creditWorker().processNext();

        verify(queue).finish(CLAIM, new Snapshot(PAID.version(), "open", "pending", null), null, null);
        server.verify();
    }

    @Test
    void keepsPurchasesWithCouponOrAmbiguousPromotionForReview() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"coupon_id\":null", "\"coupon_id\":381"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"promotions_applied\":[]", "\"promotions_applied\":[{}]"), MediaType.APPLICATION_JSON));

        var enabled = creditWorker();
        enabled.processNext();
        enabled.processNext();

        verify(queue, times(2)).finish(CLAIM, PAID, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);
        server.verify();
    }

    @Test
    void parksUnknownBuyersAndDoesNotInferProductsFromAnInconsistentTotal() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"id\":321", "\"id\":null"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"total_paid_by_customer\":\"105.00\"", "\"total_paid_by_customer\":\"104.99\""), MediaType.APPLICATION_JSON));

        var enabled = creditWorker();
        enabled.processNext();
        enabled.processNext();

        verify(queue).finish(CLAIM, PAID, null, Review.CREDIT_CUSTOMER_UNVERIFIED);
        verify(queue).finish(CLAIM, PAID, null, Review.CREDIT_AMOUNTS_UNRECONCILED);
        server.verify();
    }

    @Test
    void anInstallationWithoutCustomerScopeObservesOrdersWithoutRequestingBuyerData() {
        credential();
        when(queue.credential(CLAIM)).thenReturn(Optional.of(new Credential("protected", "read_orders", NOW)));
        server.expect(requestTo(ORDER_URL + ",currency")).andRespond(withSuccess(PAID_ORDER, MediaType.APPLICATION_JSON));

        creditWorker().processNext();

        verify(queue).finish(CLAIM, PAID, null, Review.CREDIT_CUSTOMER_SCOPE_MISSING);
        server.verify();
    }

    @Test
    void readsConfirmedRefundHistoryWithTheSameCredentialEvenWithoutCustomerScope() {
        credential();
        when(queue.credential(CLAIM)).thenReturn(Optional.of(new Credential("protected", "read_orders", NOW)));
        server.expect(requestTo(ORDER_URL + ",currency")).andRespond(withSuccess(
                PAID_ORDER.replace("\"payment_status\":\"paid\"", "\"payment_status\":\"partially_refunded\""),
                MediaType.APPLICATION_JSON));
        server.expect(requestTo(REFUND_URL)).andExpect(header("Authentication", "bearer order-token"))
                .andRespond(withSuccess("""
                        [{"status":"PAID","total_paid_diff":10500,"closed_at":"2026-12-22T11:40:00Z"},
                         {"status":"PAID","total_paid_diff":-4000,"closed_at":"2026-12-22T11:41:00Z"}]
                        """, MediaType.APPLICATION_JSON));

        creditWorker().processNext();

        var evidence = new CashbackRefundEvidence("BRL", List.of(
                new CashbackRefundEvidence.Entry("PAID", "10500", Instant.parse("2026-12-22T11:40:00Z")),
                new CashbackRefundEvidence.Entry("PAID", "-4000", Instant.parse("2026-12-22T11:41:00Z"))));
        verify(queue).finish(CLAIM, new Snapshot(PAID.version(), "open", "partially_refunded", PAID.paidAt()),
                null, evidence);
        server.verify();
    }

    @Test
    void aPauseAfterReadingTheOrderDefersBeforeReadingItsRefundHistory() {
        credential();
        Instant resume = NOW.plusSeconds(90);
        when(queue.credential(CLAIM))
                .thenReturn(Optional.of(new Credential("protected", "read_orders,read_customers", NOW)),
                        Optional.of(new Credential("protected", "read_orders,read_customers", resume)));
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"payment_status\":\"paid\"", "\"payment_status\":\"refunded\""),
                MediaType.APPLICATION_JSON));

        creditWorker().processNext();

        verify(queue).defer(CLAIM, resume);
        server.verify();
    }

    @Test
    void refundHistoryRateLimitUsesTheSharedInstallationPause() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"payment_status\":\"paid\"", "\"payment_status\":\"refunded\""),
                MediaType.APPLICATION_JSON));
        server.expect(requestTo(REFUND_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "30"));

        creditWorker().processNext();

        verify(queue).finish(CLAIM, null, new Failure("RATE_LIMIT", true, NOW.plusSeconds(30)));
        server.verify();
    }

    @Test
    void anUnpaidCancellationHasNoFinancialHistoryRequest() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess("""
                {"id":81,"store_id":991,"status":"cancelled","payment_status":"pending","currency":"BRL",
                 "updated_at":"2026-12-22T11:45:00Z"}
                """, MediaType.APPLICATION_JSON));

        creditWorker().processNext();

        verify(queue).finish(CLAIM, new Snapshot(PAID.version(), "cancelled", "pending", null),
                null, new CashbackRefundEvidence("BRL", List.of()));
        server.verify();
    }

    @Test
    void doesNotInferCapturedAmountOrApplyDiscountsTwiceWhenFieldsAreIncomplete() {
        credential();
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"total_paid_by_customer\":\"105.00\",", ""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"subtotal\":\"100.00\"", "\"subtotal\":\"90.00\""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(CREDIT_URL)).andRespond(withSuccess(
                PAID_ORDER.replace("\"quantity\":2", "\"quantity\":2.1"), MediaType.APPLICATION_JSON));

        var enabled = creditWorker();
        enabled.processNext();
        enabled.processNext();
        enabled.processNext();

        verify(queue, times(3)).finish(CLAIM, PAID, null, Review.CREDIT_AMOUNTS_UNRECONCILED);
        server.verify();
    }

    private CashbackOrderWorker creditWorker() {
        return new CashbackOrderWorker(queue, new NuvemshopCashbackOrders(oauth, api, clock), clock, true);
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
        assertThat(NuvemshopCashbackOrders.providerDelay(NOW, date)).isEqualTo(NOW.plusSeconds(60));
        date.set(HttpHeaders.RETRY_AFTER, "indefinido");
        assertThat(NuvemshopCashbackOrders.providerDelay(NOW, date)).isEqualTo(NOW);
        assertThat(NuvemshopCashbackOrders.providerDelay(NOW, null)).isEqualTo(NOW);
    }

    private void credential() {
        when(oauth.clientId()).thenReturn("721");
        when(queue.credential(CLAIM)).thenReturn(Optional.of(new Credential("protected", "read_orders,read_customers", NOW)));
        when(oauth.orderCredential(991, "protected")).thenReturn("order-token");
    }
}
