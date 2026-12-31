package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Intent;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Issue;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Reservation;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Closed;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Pending;
import br.com.nuvemcustomfields.cashback.NuvemshopCashbackCoupons.Coupon;
import br.com.nuvemcustomfields.cashback.NuvemshopCashbackCoupons.Retirement;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CashbackCheckoutReconciliationJobTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final Shop SHOP = new Shop(Kind.NUVEMSHOP, "721", "991");
    private static final Key OLD_GENERATION = new Key(SHOP, 3, UUID.randomUUID());
    private static final Key STUCK = new Key(SHOP, 7, UUID.randomUUID());

    @Test
    void sweepsOldGenerationsRetriesIssuanceAndReportsAgedReview() {
        var store = mock(NuvemshopCashbackReservationStore.class);
        var reservations = mock(CashbackCouponReservations.class);
        var settlement = mock(CashbackRedemptionSettlement.class);
        var meters = new SimpleMeterRegistry();
        when(store.stuckIssuance(any(), eq(NOW), eq(50))).thenReturn(List.of(STUCK));
        when(store.expiredAllGenerations(NOW, 50)).thenReturn(List.of(OLD_GENERATION));
        when(settlement.reconcile(OLD_GENERATION)).thenReturn(Outcome.RELEASED);
        when(store.agedReviewCount(any())).thenReturn(2L);

        new CashbackCheckoutReconciliationJob(store, reservations, settlement,
                Clock.fixed(NOW, ZoneOffset.UTC), meters).reconcile();

        verify(reservations).reconcile(STUCK);
        verify(settlement).reconcile(OLD_GENERATION);
        verify(store).audit(eq(991L), eq(3L), eq(OLD_GENERATION.request()), eq(null), eq("RELEASED"),
                eq(null), eq(null), eq(null));
        assertThat(meters.get("cashback.checkout.released").counter().count()).isEqualTo(1);
        assertThat(meters.get("cashback.checkout.review.aged").gauge().value()).isEqualTo(2);
    }

    @Test
    void observeRetiresAndWaitsGraceThenReleasesOnlyWithoutCouponUse() {
        var store = mock(NuvemshopCashbackReservationStore.class);
        var coupons = mock(NuvemshopCashbackCoupons.class);
        var properties = new CashbackCheckoutProperties(true, Set.of(991L), "s".repeat(32), null, null,
                Duration.ofMinutes(30), Duration.ofMinutes(5), Duration.ofMinutes(60), Duration.ofDays(3),
                30, null);
        var platform = new NuvemshopCashbackCheckoutPlatform(store, coupons, properties,
                Clock.fixed(NOW, ZoneOffset.UTC), "721");
        var key = new Key(SHOP, 7, UUID.randomUUID());
        var terms = new Terms("80", "cart", "session", Currency.getInstance("BRL"), new BigDecimal("20.00"),
                new BigDecimal("100.00"), 1, NOW.minusSeconds(60));

        // First observation after expiry: retire + grace, hold stays.
        when(store.stored(key)).thenReturn(Optional.of(stored(key, terms, null)));
        when(coupons.retire(eq(991L), eq("555"), eq("CBSECRETCODE"))).thenReturn(Retirement.RETIRED);
        assertThat(platform.observe(key)).isInstanceOf(Pending.class);
        verify(store).startGrace(eq(key), any());

        // Grace elapsed but coupon was used with no settled order: REVIEW, never release.
        when(store.stored(key)).thenReturn(Optional.of(stored(key, terms, NOW.minusSeconds(1))));
        when(coupons.lookup(991, "CBSECRETCODE")).thenReturn(Optional.of(
                new Coupon("555", "CBSECRETCODE", false, 1, "absolute", new BigDecimal("20.00"), 1)));
        assertThat(platform.observe(key)).isInstanceOf(Pending.class);
        verify(store).markReview(key, "COUPON_USED_NO_ORDER");

        // Grace elapsed, coupon retired and unused: definitive closure releases the hold.
        when(coupons.lookup(991, "CBSECRETCODE")).thenReturn(Optional.of(
                new Coupon("555", "CBSECRETCODE", false, 0, "absolute", new BigDecimal("20.00"), 1)));
        assertThat(platform.observe(key)).isEqualTo(new Closed(key, "CBSECRETCODE"));

        // Retirement alone never proves closure to the core.
        assertThat(platform.retire(key)).isFalse();
    }

    @Test
    void issueRecordsProviderIdAndEmailHashFromTheAttestedIntent() {
        var store = mock(NuvemshopCashbackReservationStore.class);
        var coupons = mock(NuvemshopCashbackCoupons.class);
        var properties = new CashbackCheckoutProperties(true, Set.of(991L), "s".repeat(32), null, null,
                Duration.ofMinutes(30), Duration.ofMinutes(5), Duration.ofMinutes(60), Duration.ofDays(3),
                30, null);
        var platform = new NuvemshopCashbackCheckoutPlatform(store, coupons, properties,
                Clock.fixed(NOW, ZoneOffset.UTC), "721");
        var key = new Key(SHOP, 7, UUID.randomUUID());
        var terms = new Terms("80", "cart", "session", Currency.getInstance("BRL"), new BigDecimal("20.00"),
                new BigDecimal("100.00"), 1, NOW.plusSeconds(1800));
        var intent = new Intent(key, "80", "cart", "session", Currency.getInstance("BRL"),
                new BigDecimal("100.00"), new BigDecimal("20.00"));
        String hash = CashbackCheckoutService.emailHash("comprador@example.com");
        String proof = platform.attest(intent, hash);
        assertThat(platform.verify(SHOP, proof)).contains(intent);
        assertThat(platform.verify(SHOP, proof)).isEmpty();
        when(coupons.issue(991, key, terms)).thenReturn(
                new Coupon("555", "CBSECRETCODE", true, 0, "absolute", new BigDecimal("20.00"), 1));

        Issue issue = platform.issue(key, terms);

        assertThat(issue).isInstanceOf(br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Issued.class);
        verify(store).recordCoupon(key, "555", hash);
    }

    private NuvemshopCashbackReservationStore.Stored stored(Key key, Terms terms, Instant releaseAfter) {
        return new NuvemshopCashbackReservationStore.Stored(new Reservation(key, terms, "CBSECRETCODE", false),
                80, "RESERVED", null, null, false, "555", null, null, releaseAfter, null);
    }
}
