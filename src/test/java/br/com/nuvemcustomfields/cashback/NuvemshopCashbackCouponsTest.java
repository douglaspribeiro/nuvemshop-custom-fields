package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.CouponUnavailable;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.NuvemshopCashbackCoupons.Retirement;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class NuvemshopCashbackCouponsTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final Key KEY = new Key(new Shop(Kind.NUVEMSHOP, "721", "991"), 7,
            UUID.fromString("df43186c-0513-451a-91bb-696e9f572828"));
    private static final Terms TERMS = new Terms("80", "cart", "session", Currency.getInstance("BRL"),
            new BigDecimal("20.00"), new BigDecimal("100.00"), 1, NOW.plusSeconds(1800));
    private static final String COUPONS = "https://api.nuvemshop.com.br/2025-03/991/coupons";

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final RestClient.Builder client = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    private final NuvemshopCashbackCoupons coupons =
            new NuvemshopCashbackCoupons(db, oauth, client.build(), "s".repeat(32));

    @BeforeEach
    void access() throws Exception {
        when(oauth.clientId()).thenReturn("721");
        when(oauth.orderCredential(991, "protected")).thenReturn("coupon-token");
        var row = mock(ResultSet.class);
        when(row.getString("token_ciphertext")).thenReturn("protected");
        when(row.getString("scopes")).thenReturn("read_orders,read_customers,write_coupons");
        when(row.getLong("generation")).thenReturn(7L);
        when(db.query(contains("FROM cashback_installations"), any(RowMapper.class), eq("721"), eq(991L)))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(row, 0)));
    }

    @Test
    void derivesALongDeterministicSecretCodePerReservationAndGeneration() {
        String code = coupons.codeFor(KEY);
        assertThat(code).hasSizeGreaterThanOrEqualTo(24).matches("CB[A-Z0-9]+");
        assertThat(coupons.codeFor(KEY)).isEqualTo(code);
        assertThat(coupons.codeFor(new Key(KEY.shop(), 8, KEY.request()))).isNotEqualTo(code);
        assertThat(coupons.codeFor(new Key(KEY.shop(), 7, UUID.randomUUID()))).isNotEqualTo(code);
    }

    @Test
    void createsAbsoluteSingleUseCouponWithMinimumAndNoCombination() {
        String code = coupons.codeFor(KEY);
        server.expect(requestTo(COUPONS + "?q=" + code)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(COUPONS)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authentication", "bearer coupon-token"))
                .andExpect(content().json("""
                        {"code":"%s","type":"absolute","value":"20.00","valid":true,"max_uses":1,
                         "min_price":"100.00","includes_shipping":false,"combines_with_other_discounts":false}
                        """.formatted(code)))
                .andRespond(withSuccess("""
                        {"id":555,"code":"%s","type":"absolute","value":"20.00","valid":true,"used":0,"max_uses":1}
                        """.formatted(code), MediaType.APPLICATION_JSON));

        var issued = coupons.issue(991, KEY, TERMS);

        assertThat(issued.id()).isEqualTo("555");
        assertThat(issued.code()).isEqualTo(code);
        server.verify();
    }

    @Test
    void issueIsIdempotentWhenTheCouponAlreadyExists() {
        String code = coupons.codeFor(KEY);
        server.expect(requestTo(COUPONS + "?q=" + code)).andRespond(withSuccess("""
                [{"id":555,"code":"%s","type":"absolute","value":"20.00","valid":true,"used":0,"max_uses":1}]
                """.formatted(code), MediaType.APPLICATION_JSON));

        assertThat(coupons.issue(991, KEY, TERMS).id()).isEqualTo("555");
        server.verify();
    }

    @Test
    void duplicateCreateFallsBackToLookupByCode() {
        String code = coupons.codeFor(KEY);
        server.expect(requestTo(COUPONS + "?q=" + code)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(COUPONS)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));
        server.expect(requestTo(COUPONS + "?q=" + code)).andRespond(withSuccess("""
                [{"id":556,"code":"%s","type":"absolute","value":"20.00","valid":true,"used":0,"max_uses":1}]
                """.formatted(code), MediaType.APPLICATION_JSON));

        assertThat(coupons.issue(991, KEY, TERMS).id()).isEqualTo("556");
        server.verify();
    }

    @Test
    void usedOrDivergentCouponIsNeverIssued() {
        String code = coupons.codeFor(KEY);
        server.expect(requestTo(COUPONS + "?q=" + code)).andRespond(withSuccess("""
                [{"id":555,"code":"%s","type":"absolute","value":"20.00","valid":true,"used":1,"max_uses":1}]
                """.formatted(code), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> coupons.issue(991, KEY, TERMS)).isInstanceOf(CouponUnavailable.class);
        server.verify();
    }

    @Test
    void retireInvalidatesTheCouponAndReportsNotFound() {
        server.expect(requestTo(COUPONS + "/555")).andExpect(method(HttpMethod.PUT))
                .andExpect(content().json("{\"valid\":false}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(COUPONS + "/556")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThat(coupons.retire(991, "555", coupons.codeFor(KEY))).isEqualTo(Retirement.RETIRED);
        assertThat(coupons.retire(991, "556", coupons.codeFor(KEY))).isEqualTo(Retirement.NOT_FOUND);
        server.verify();
    }

    @Test
    void missingWriteCouponsScopeFailsClosedWithoutCallingThePlatform() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("token_ciphertext")).thenReturn("protected");
        when(row.getString("scopes")).thenReturn("read_orders,read_customers");
        when(row.getLong("generation")).thenReturn(7L);
        when(db.query(contains("FROM cashback_installations"), any(RowMapper.class), eq("721"), eq(991L)))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(row, 0)));

        assertThatThrownBy(() -> coupons.issue(991, KEY, TERMS)).isInstanceOf(CouponUnavailable.class);
        assertThat(coupons.retire(991, "555", coupons.codeFor(KEY))).isEqualTo(Retirement.UNKNOWN);
        server.verify();
    }
}
