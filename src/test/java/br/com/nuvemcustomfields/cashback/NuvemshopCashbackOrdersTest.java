package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackRefundEvidence.Entry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.client.RestClient;

class NuvemshopCashbackOrdersTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final String ORDER_URL = "https://api.nuvemshop.com.br/2025-03/991/orders/81"
            + "?fields=id,store_id,status,payment_status,updated_at,paid_at";
    private static final String REFUND_URL = "https://api.nuvemshop.com.br/2025-03/991/orders/81/history/values";

    @Test
    void buildsNuvemshopReferencesScopedToTheAppStoreAndNumericOrder() {
        var reference = NuvemshopCashbackOrders.reference("721", 991, 81);

        assertThat(reference.shop().platform()).isEqualTo(Kind.NUVEMSHOP);
        assertThat(reference.shop().appId()).isEqualTo("721");
        assertThat(reference.shop().externalId()).isEqualTo("991");
        assertThat(reference.externalId()).isEqualTo("81");
        assertThat(reference).isNotEqualTo(NuvemshopCashbackOrders.reference("722", 991, 81));
        assertThat(reference).isNotEqualTo(NuvemshopCashbackOrders.reference("721", 992, 81));
        assertThatThrownBy(() -> NuvemshopCashbackOrders.reference(null, 991, 81))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NuvemshopCashbackOrders.reference(" ", 991, 81))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsOnlyPositiveNumericLegacyIdentifiers() {
        assertThat(NuvemshopCashbackOrders.legacyId("81")).isEqualTo(81L);
        assertThat(NuvemshopCashbackOrders.legacyId("1")).isEqualTo(1L);
        assertThat(NuvemshopCashbackOrders.legacyId("9223372036854775807")).isEqualTo(Long.MAX_VALUE);
        for (String invalid : new String[] {"", "0", "081", "-1", "81 ", "gid://shopify/Order/81",
                "12345678901234567890", "81.0", "abc"}) {
            assertThatThrownBy(() -> NuvemshopCashbackOrders.legacyId(invalid))
                    .as("identificador %s", invalid)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void opensOnlyTheClaimStoreAndReadsItsOrderWithItsOwnCredential() {
        var oauth = mock(CashbackOAuth.class);
        when(oauth.clientId()).thenReturn("721");
        when(oauth.orderCredential(991, "protected")).thenReturn("order-token");
        var client = RestClient.builder();
        var server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo(ORDER_URL)).andExpect(header("Authentication", "bearer order-token"))
                .andRespond(withSuccess("""
                        {"id":81,"store_id":"991","status":"open","payment_status":"pending",
                         "updated_at":"2026-12-22T11:45:00Z"}
                        """, MediaType.APPLICATION_JSON));
        var source = new NuvemshopCashbackOrders(oauth, client.build(), Clock.fixed(NOW, ZoneOffset.UTC));
        var claim = new Claim(7, 991, 2, 81, 1, 1, "lease");

        var reading = source.open(claim, "protected").read(false, false);

        assertThat(reading.credit()).isNull();
        assertThat(reading.snapshot().paymentStatus()).isEqualTo("pending");
        verify(oauth).orderCredential(991, "protected");
        verify(oauth, never()).orderCredential(992, "protected");
        server.verify();
    }

    @Test
    void readsRefundHistoryIntoNormalizedTimestampsAndDropsMalformedDates() {
        var oauth = mock(CashbackOAuth.class);
        when(oauth.clientId()).thenReturn("721");
        when(oauth.orderCredential(991, "protected")).thenReturn("order-token");
        var client = RestClient.builder();
        var server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo(REFUND_URL)).andExpect(header("Authentication", "bearer order-token"))
                .andRespond(withSuccess("""
                        [{"status":"PAID","total_paid_diff":-4000,"closed_at":"2026-12-22T11:41:00Z"},
                         {"status":"PAID","total_paid_diff":-1000,"closed_at":"not-a-date"}]
                        """, MediaType.APPLICATION_JSON));
        var source = new NuvemshopCashbackOrders(oauth, client.build(), Clock.fixed(NOW, ZoneOffset.UTC));
        var claim = new Claim(7, 991, 2, 81, 1, 1, "lease");

        var evidence = source.open(claim, "protected").refunds("BRL");

        assertThat(evidence.entries()).containsExactly(
                new Entry("PAID", "-4000", Instant.parse("2026-12-22T11:41:00Z")),
                new Entry("PAID", "-1000", null));
        server.verify();
    }

    @Test
    @SuppressWarnings("unchecked")
    void attributesOurCashbackCouponSoEarnOnRedemptionPolicyApplies() {
        var oauth = mock(CashbackOAuth.class);
        when(oauth.clientId()).thenReturn("721");
        when(oauth.orderCredential(991, "protected")).thenReturn("order-token");
        var db = mock(JdbcTemplate.class);
        when(db.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(java.util.List.of(true));
        var client = RestClient.builder();
        var server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo(ORDER_URL
                        + ",customer,currency,products,subtotal,total,total_paid_by_customer,"
                        + "total_paid_by_customer_including_fees,shipping_cost_customer,discount,"
                        + "discount_gateway,discount_coupon,coupon_id,coupon,promotional_discount"))
                .andRespond(withSuccess("""
                        {"id":81,"store_id":"991","status":"open","payment_status":"paid",
                         "updated_at":"2026-12-22T11:45:00Z","paid_at":"2026-12-22T11:40:00Z",
                         "customer":{"id":321,"email":"buyer@example.com"},"currency":"BRL",
                         "products":[{"price":"50.00","quantity":2}],
                         "subtotal":"100.00","total":"95.00","total_paid_by_customer":"95.00",
                         "total_paid_by_customer_including_fees":"95.00","shipping_cost_customer":"15.00",
                         "discount":"20.00","discount_gateway":"10.00","discount_coupon":"10.00",
                         "coupon_id":"555","coupon":[{"id":555}],
                         "promotional_discount":{"total_discount_amount":"0.00","contents":[],"promotions_applied":[]}}
                        """, MediaType.APPLICATION_JSON));
        var source = new NuvemshopCashbackOrders(oauth, client.build(),
                Clock.fixed(NOW, ZoneOffset.UTC), db);
        var claim = new Claim(7, 991, 2, 81, 1, 1, "lease");

        var reading = source.open(claim, "protected").read(true, true);

        assertThat(reading.credit()).isInstanceOfSatisfying(
                br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Merchandise.class, merchandise -> {
                    assertThat(merchandise.amounts().redemption())
                            .isEqualTo(CashbackCalculation.Redemption.CASHBACK_USED);
                    assertThat(merchandise.amounts().productBase()).isEqualByComparingTo("80.00");
                });
        server.verify();
    }
}
