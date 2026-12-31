package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Quote;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Result;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Status;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CashbackCheckoutServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final String EMAIL = "comprador@example.com";
    private static final UUID QUOTE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID REQUEST_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final CashbackCouponReservations reservations = mock(CashbackCouponReservations.class);
    private final NuvemshopCashbackCheckoutPlatform platform = mock(NuvemshopCashbackCheckoutPlatform.class);
    private final NuvemshopCashbackReservationStore store = mock(NuvemshopCashbackReservationStore.class);
    private final CashbackCheckoutProperties properties = new CashbackCheckoutProperties(true, Set.of(991L),
            "s".repeat(32), new BigDecimal("50.00"), new BigDecimal("100.00"), Duration.ofMinutes(30),
            Duration.ofMinutes(5), Duration.ofMinutes(60), Duration.ofDays(3), 30, null);
    private final CashbackCheckoutService service = new CashbackCheckoutService(db, oauth, properties,
            reservations, platform, store, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void installation() throws Exception {
        when(oauth.clientId()).thenReturn("721");
        var row = mock(ResultSet.class);
        when(row.getLong("generation")).thenReturn(7L);
        when(row.getString("scopes")).thenReturn("read_orders,read_customers,write_coupons");
        when(row.getObject("widget_paused_generation", Long.class)).thenReturn(null);
        when(db.query(contains("widget_paused_generation FROM cashback_installations"), any(RowMapper.class),
                eq("721"), eq(991L)))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(row, 0)));
        when(db.queryForList(contains("FROM cashback_credits"), eq(Long.class), eq("721"), eq(991L), eq(7L),
                eq(EMAIL))).thenReturn(List.of(80L));
        when(platform.attest(any(), any())).thenReturn("proof");
        when(store.redeemedToday(any(), eq(80L))).thenReturn(BigDecimal.ZERO);
    }

    @Test
    void quoteShowsBalanceOnlyForTheMatchingEmailAndPersistsASingleUseQuote() {
        when(reservations.quote(any(), eq("proof"))).thenReturn(Optional.of(
                new Quote(Currency.getInstance("BRL"), new BigDecimal("50.00"), new BigDecimal("20.00"))));
        when(db.update(contains("INSERT INTO cashback_checkout_quotes"), any(Object[].class))).thenReturn(1);

        var result = service.quote(991, EMAIL, "80", "cart", "session", "BRL", new BigDecimal("100.00"));

        assertThat(result.available()).isTrue();
        assertThat(result.quoteId()).isNotNull();
        assertThat(result.applicable()).isEqualByComparingTo("20.00");
        assertThat(result.remaining()).isEqualByComparingTo("30.00");
        verify(store).audit(eq(991L), eq(7L), eq(null), any(), eq("QUOTE"), eq(new BigDecimal("20.00")),
                eq("BRL"), eq(null));
    }

    @Test
    void quoteIsUniformlyUnavailableWithoutBalancePilotOrScope() {
        when(db.queryForList(contains("FROM cashback_credits"), eq(Long.class), eq("721"), eq(991L), eq(7L),
                eq("outro@example.com"))).thenReturn(List.of());

        var noBuyer = service.quote(991, "outro@example.com", null, "cart", "session", "BRL",
                new BigDecimal("100.00"));
        var outsidePilot = service.quote(992, EMAIL, null, "cart", "session", "BRL", new BigDecimal("100.00"));
        var wrongCustomer = service.quote(991, EMAIL, "81", "cart", "session", "BRL", new BigDecimal("100.00"));

        for (var result : List.of(noBuyer, outsidePilot, wrongCustomer)) {
            assertThat(result.available()).isFalse();
            assertThat(result.quoteId()).isNull();
            assertThat(result.availableAmount()).isEqualByComparingTo("0");
            assertThat(result.applicable()).isEqualByComparingTo("0");
        }
        verify(db, never()).update(contains("INSERT INTO cashback_checkout_quotes"), any(Object[].class));
    }

    @Test
    void quoteAppliesPilotCapsPerRedemptionAndPerDay() {
        when(reservations.quote(any(), eq("proof"))).thenReturn(Optional.of(
                new Quote(Currency.getInstance("BRL"), new BigDecimal("500.00"), new BigDecimal("80.00"))));
        when(db.update(contains("INSERT INTO cashback_checkout_quotes"), any(Object[].class))).thenReturn(1);

        assertThat(service.quote(991, EMAIL, null, "cart", "session", "BRL", new BigDecimal("1000.00"))
                .applicable()).isEqualByComparingTo("50.00");

        when(store.redeemedToday(any(), eq(80L))).thenReturn(new BigDecimal("90.00"));
        assertThat(service.quote(991, EMAIL, null, "cart", "session", "BRL", new BigDecimal("1000.00"))
                .applicable()).isEqualByComparingTo("10.00");
    }

    @Test
    void applyConsumesTheQuoteOnceAndRetryWithSameRequestReturnsTheSameCoupon() throws Exception {
        storedQuote(null, null);
        when(db.update(contains("UPDATE cashback_checkout_quotes SET consumed_at"), any(Object[].class)))
                .thenReturn(1);
        var terms = new Terms("80", "cart", "session", Currency.getInstance("BRL"), new BigDecimal("20.00"),
                new BigDecimal("100.00"), 1, NOW.plusSeconds(1800));
        when(reservations.reserve(any(), eq("proof")))
                .thenReturn(new Result(Status.ISSUED, "CBSECRETCODE", terms));

        var applied = service.apply(991, QUOTE_ID, REQUEST_ID, EMAIL, "cart", "session", "BRL",
                new BigDecimal("100.00"), false, false);
        assertThat(applied.status()).isEqualTo("coupon_issued");
        assertThat(applied.couponCode()).isEqualTo("CBSECRETCODE");

        storedQuote(NOW, REQUEST_ID.toString());
        storedReservation("RESERVED", "CBSECRETCODE");
        var retry = service.apply(991, QUOTE_ID, REQUEST_ID, EMAIL, "cart", "session", "BRL",
                new BigDecimal("100.00"), false, false);
        assertThat(retry.status()).isEqualTo("coupon_issued");
        assertThat(retry.couponCode()).isEqualTo("CBSECRETCODE");

        var replay = service.apply(991, QUOTE_ID, UUID.randomUUID(), EMAIL, "cart", "session", "BRL",
                new BigDecimal("100.00"), false, false);
        assertThat(replay.status()).isEqualTo("changed");
        verify(reservations).reserve(any(), eq("proof"));
    }

    @Test
    void applyRequiresExplicitConfirmationToReplaceAnExistingCoupon() throws Exception {
        storedQuote(null, null);

        var result = service.apply(991, QUOTE_ID, REQUEST_ID, EMAIL, "cart", "session", "BRL",
                new BigDecimal("100.00"), true, false);

        assertThat(result.status()).isEqualTo("replace_confirmation_required");
        verify(db, never()).update(contains("UPDATE cashback_checkout_quotes SET consumed_at"),
                any(Object[].class));
        verify(reservations, never()).reserve(any(), any());
    }

    @Test
    void removeAndConfirmRequireTheReservationEmailAndStartTheGraceWindow() throws Exception {
        storedReservation("RESERVED", "CBSECRETCODE");

        assertThat(service.remove(991, REQUEST_ID, "outro@example.com").status()).isEqualTo("not_found");
        verify(platform, never()).retireCoupon(any());

        var removed = service.remove(991, REQUEST_ID, EMAIL);
        assertThat(removed.status()).isEqualTo("removed_pending_release");
        assertThat(removed.releaseAfter()).isEqualTo(NOW.plus(Duration.ofMinutes(60)));
        verify(platform).retireCoupon(any());
        verify(store).startGrace(any(), eq(NOW.plus(Duration.ofMinutes(60))));

        assertThat(service.confirm(991, REQUEST_ID, EMAIL, true).status()).isEqualTo("confirmed");
        verify(store).audit(eq(991L), eq(7L), eq(REQUEST_ID), eq(null), eq("CONFIRMED"),
                eq(new BigDecimal("20.00")), eq("BRL"), eq(null));
    }

    private void storedQuote(Instant consumedAt, String consumedBy) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("generation")).thenReturn(7L);
        when(row.getLong("customer_id")).thenReturn(80L);
        when(row.getBytes("buyer_email_hash")).thenReturn(
                HexFormat.of().parseHex(CashbackCheckoutService.emailHash(EMAIL)));
        when(row.getBytes("checkout_cart")).thenReturn("cart".getBytes(StandardCharsets.UTF_8));
        when(row.getBytes("checkout_session")).thenReturn("session".getBytes(StandardCharsets.UTF_8));
        when(row.getString("currency")).thenReturn("BRL");
        when(row.getBigDecimal("eligible_base")).thenReturn(new BigDecimal("100.00"));
        when(row.getBigDecimal("applicable_amount")).thenReturn(new BigDecimal("20.00"));
        when(row.getObject("expires_at", LocalDateTime.class))
                .thenReturn(LocalDateTime.ofInstant(NOW.plusSeconds(300), ZoneOffset.UTC));
        when(row.getObject("consumed_at", LocalDateTime.class)).thenReturn(consumedAt == null ? null
                : LocalDateTime.ofInstant(consumedAt, ZoneOffset.UTC));
        when(row.getString("consumed_by_request")).thenReturn(consumedBy);
        when(db.query(contains("FROM cashback_checkout_quotes"), any(RowMapper.class), eq("721"), eq(991L),
                eq(QUOTE_ID.toString())))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(row, 0)));
    }

    private void storedReservation(String state, String coupon) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("generation")).thenReturn(7L);
        when(row.getLong("customer_id")).thenReturn(80L);
        when(row.getString("state")).thenReturn(state);
        when(row.getObject("coupon_closed_at")).thenReturn(null);
        when(row.getBytes("buyer_email_hash")).thenReturn(
                HexFormat.of().parseHex(CashbackCheckoutService.emailHash(EMAIL)));
        when(row.getBigDecimal("discount_amount")).thenReturn(new BigDecimal("20.00"));
        when(row.getString("currency")).thenReturn("BRL");
        when(row.getObject("coupon_expires_at", LocalDateTime.class))
                .thenReturn(LocalDateTime.ofInstant(NOW.plusSeconds(1800), ZoneOffset.UTC));
        when(row.getBytes("coupon_reference")).thenReturn(coupon.getBytes(StandardCharsets.UTF_8));
        when(db.query(contains("FROM cashback_redemptions"), any(RowMapper.class), eq("721"), eq(991L),
                eq(REQUEST_ID.toString())))
                .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(row, 0)));
    }
}
