package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCheckoutSettlementService.Customer;
import br.com.nuvemcustomfields.cashback.CashbackCheckoutSettlementService.ProviderOrder;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Reservation;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Paid;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CashbackCheckoutSettlementServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final String EMAIL = "comprador@example.com";
    private static final Key KEY = new Key(new Shop(Kind.NUVEMSHOP, "721", "991"), 7,
            UUID.fromString("22222222-2222-2222-2222-222222222222"));
    private static final Terms TERMS = new Terms("80", "cart", "session", Currency.getInstance("BRL"),
            new BigDecimal("20.00"), new BigDecimal("100.00"), 1, NOW.plusSeconds(1800));

    private final NuvemshopCashbackReservationStore store = mock(NuvemshopCashbackReservationStore.class);
    private final NuvemshopCashbackCoupons coupons = mock(NuvemshopCashbackCoupons.class);
    private final NuvemshopCashbackCheckoutPlatform platform = mock(NuvemshopCashbackCheckoutPlatform.class);
    private final CashbackRedemptionSettlement settlement = mock(CashbackRedemptionSettlement.class);
    private final CashbackCheckoutProperties properties = new CashbackCheckoutProperties(true, Set.of(991L),
            "s".repeat(32), null, null, Duration.ofMinutes(30), Duration.ofMinutes(5),
            Duration.ofMinutes(60), Duration.ofDays(3), 30, null);
    private ProviderOrder order;
    private final CashbackCheckoutSettlementService service = new CashbackCheckoutSettlementService(store, coupons,
            platform, settlement, properties, (storeId, orderId, token) -> order,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void reservation() {
        when(store.hasAnyReservation(991)).thenReturn(true);
        when(coupons.access(991)).thenReturn(Optional.of(
                new NuvemshopCashbackCoupons.Access("token", "read_orders,read_customers,write_coupons", 7)));
        when(store.findByCoupon(991, "CBSECRETCODE", "555")).thenReturn(Optional.of(KEY));
        when(store.stored(KEY)).thenReturn(Optional.of(stored("RESERVED", false)));
    }

    @Test
    void paidOrderWithMatchingCouponEmailAndAmountSettles() throws Exception {
        order = paidOrder(EMAIL, "20.00", NOW.plusSeconds(600), NOW);
        when(settlement.reconcilePaid(any())).thenReturn(Outcome.CONSUMED);

        assertThat(service.onOrder(991, 211)).contains(Outcome.CONSUMED);

        var evidence = ArgumentCaptor.forClass(Paid.class);
        verify(settlement).reconcilePaid(evidence.capture());
        assertThat(evidence.getValue().coupon()).isEqualTo("CBSECRETCODE");
        assertThat(evidence.getValue().couponProviderId()).isEqualTo("555");
        assertThat(evidence.getValue().buyerEmailHash())
                .isEqualTo(CashbackCheckoutService.emailHash(EMAIL));
        verify(store).audit(eq(991L), eq(7L), eq(KEY.request()), eq(null), eq("SETTLED"),
                eq(new BigDecimal("20.00")), eq("BRL"), eq(211L));
    }

    @Test
    void emailOrAmountDivergenceGoesToReviewWithoutDebit() throws Exception {
        order = paidOrder("outro@example.com", "20.00", NOW.plusSeconds(600), NOW);
        // Guest checkout with a different customer id and a different email.
        order = new ProviderOrder(order.id(), order.store(), order.status(), order.paymentStatus(), order.paidAt(),
                order.createdAt(), order.currency(), "outro@example.com", new Customer("81", "outro@example.com"),
                order.couponDiscount(), order.couponId(), order.coupon(), order.paidTotal());

        assertThat(service.onOrder(991, 211)).contains(Outcome.REVIEW);
        verify(store).markReview(KEY, "EMAIL_MISMATCH");
        verify(settlement, never()).reconcilePaid(any());

        order = paidOrder(EMAIL, "15.00", NOW.plusSeconds(600), NOW);
        assertThat(service.onOrder(991, 211)).contains(Outcome.REVIEW);
        verify(store).markReview(KEY, "AMOUNT_MISMATCH");
        verify(settlement, never()).reconcilePaid(any());
    }

    @Test
    void latePaymentSettlesOnlyWhenOrderWasCreatedInsideValidityAndWindow() throws Exception {
        when(settlement.reconcilePaid(any())).thenReturn(Outcome.CONSUMED);
        order = paidOrder(EMAIL, "20.00", NOW.plus(Duration.ofDays(2)), NOW.plusSeconds(600));
        assertThat(service.onOrder(991, 211)).contains(Outcome.CONSUMED);

        order = paidOrder(EMAIL, "20.00", NOW.plus(Duration.ofDays(10)), NOW.plusSeconds(600));
        assertThat(service.onOrder(991, 211)).contains(Outcome.REVIEW);
        verify(store).markReview(KEY, "LATE_PAYMENT");

        order = paidOrder(EMAIL, "20.00", NOW.plus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(1)));
        assertThat(service.onOrder(991, 211)).contains(Outcome.REVIEW);
    }

    @Test
    void cancelledOrderRetiresCouponAndReleasesOnlyAfterGrace() throws Exception {
        order = new ProviderOrder("211", "991", "cancelled", "voided", null, NOW.toString(), "BRL", EMAIL,
                new Customer("80", EMAIL), "20.00", "555",
                new ObjectMapper().readTree("[{\"code\":\"CBSECRETCODE\"}]"), "80.00");

        assertThat(service.onOrder(991, 211)).contains(Outcome.PENDING);

        verify(platform).retireCoupon(KEY);
        verify(store).noteOrderClosed(KEY, 211, "CANCELLED");
        verify(store).startGrace(KEY, NOW.plus(Duration.ofMinutes(60)));
        verify(settlement, never()).reconcilePaid(any());
    }

    @Test
    void unknownCouponAndPaidAfterReleaseNeverDebitAutomatically() throws Exception {
        when(store.findByCoupon(991, "CBSECRETCODE", "555")).thenReturn(Optional.empty());
        order = paidOrder(EMAIL, "20.00", NOW.plusSeconds(600), NOW);
        assertThat(service.onOrder(991, 211)).isEmpty();

        when(store.findByCoupon(991, "CBSECRETCODE", "555")).thenReturn(Optional.of(KEY));
        when(store.stored(KEY)).thenReturn(Optional.of(stored("RELEASED", true)));
        assertThat(service.onOrder(991, 211)).contains(Outcome.REVIEW);
        verify(store).markReview(KEY, "PAID_AFTER_RELEASE");
        verify(settlement, never()).reconcilePaid(any());
    }

    private ProviderOrder paidOrder(String email, String discount, Instant paidAt, Instant createdAt)
            throws Exception {
        return new ProviderOrder("211", "991", "open", "paid", paidAt.toString(), createdAt.toString(), "BRL",
                email, new Customer("80", email), discount, "555",
                new ObjectMapper().readTree("[{\"code\":\"CBSECRETCODE\"}]"), "80.00");
    }

    private NuvemshopCashbackReservationStore.Stored stored(String state, boolean closed) {
        return new NuvemshopCashbackReservationStore.Stored(
                new Reservation(KEY, TERMS, "CBSECRETCODE", closed), 80, state, null, null, false, "555",
                CashbackCheckoutService.emailHash(EMAIL), null, null, null);
    }
}
