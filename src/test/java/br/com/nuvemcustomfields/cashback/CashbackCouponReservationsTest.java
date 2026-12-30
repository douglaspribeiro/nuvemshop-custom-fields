package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.*;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class CashbackCouponReservationsTest {
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Shop NUVEM = new Shop(Kind.NUVEMSHOP, "721", "991");
    private static final Shop SHOPIFY = new Shop(Kind.SHOPIFY, "721", "991");
    private static final String CART = "gid://synthetic/Cart/81";
    private static final UUID REQUEST = UUID.fromString("df43186c-0513-451a-91bb-696e9f572828");
    private static final CashbackRules.Settings RULE = new CashbackRules.Settings(
            BRL, money("10"), money("50"), 0, 10, money("20"));
    private Instant now = NOW;
    private final FakePlatform nuvem = new FakePlatform(NUVEM, "30", () -> now);
    private final FakePlatform shopify = new FakePlatform(SHOPIFY, "30", () -> now);
    private final Clock clock = new Clock() {
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    };
    private final CashbackCouponReservations service =
            new CashbackCouponReservations(true, clock, Map.of(Kind.NUVEMSHOP, nuvem, Kind.SHOPIFY, shopify));

    @Test
    void quotesOnlyAfterVerificationWithinTheRequestedPlatformAndWhenEnabled() {
        nuvem.proofs.put("verified", intent(NUVEM, REQUEST, CART, BRL, "20"));
        shopify.proofs.put("verified", intent(NUVEM, REQUEST, CART, BRL, "20"));

        assertThat(service.quote(NUVEM, "verified")).contains(new Quote(BRL, money("30"), money("20")));
        assertThat(service.quote(NUVEM, "missing")).isEmpty();
        assertThat(service.quote(SHOPIFY, "verified")).isEmpty();
        var disabled = new CashbackCouponReservations(false, clock, Map.of(Kind.NUVEMSHOP, nuvem));
        assertThat(disabled.quote(NUVEM, "verified")).isEmpty();
        assertThat(nuvem.issueCalls).hasValue(0);
        assertThat(nuvem.rows).isEmpty();
    }

    @Test
    void reservesAnExactAuthorizedAmountAndReturnsTheSameCouponOnReplay() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        var first = service.reserve(NUVEM, "proof");
        var replay = service.reserve(NUVEM, "proof");

        assertThat(first.status()).isEqualTo(ISSUED);
        assertThat(replay).isEqualTo(first);
        assertThat(first.terms()).isEqualTo(new Terms("buyer", CART, "session", BRL,
                money("20"), money("100"), 1, NOW.plusSeconds(86400)));
        assertThat(nuvem.rows.keySet()).containsExactly(intent.key());
        assertThat(nuvem.coupons.keySet()).containsExactly(intent.key());
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void expiresAtTheFirstAllocatedCreditAndComputesTheMinimumWithCeilingRounding() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "10.01");
        var credits = List.of(new Credit(1, money("5"), NOW.plusSeconds(900)),
                new Credit(2, money("10"), NOW.plusSeconds(1600)));
        var rule = new CashbackRules.Settings(BRL, money("10"), money("50"), 0, 10, money("19"));

        var plan = CashbackCouponReservations.plan(intent, rule, NOW, credits).orElseThrow();
        assertThat(plan.terms().expiresAt()).isEqualTo(NOW.plusSeconds(900));
        assertThat(plan.terms().minimumBase()).isEqualByComparingTo("52.69");
        assertThat(plan.allocations()).containsExactly(new Allocation(1, money("5")),
                new Allocation(2, money("5.01")));
    }

    @Test
    void simultaneousCheckoutsCannotReserveMoreThanTheSameAvailableBalance() throws Exception {
        var first = intent(NUVEM, REQUEST, CART, BRL, "20");
        var second = intent(NUVEM, UUID.randomUUID(), "another-cart", BRL, "20");
        nuvem.proofs.put("first", first);
        nuvem.proofs.put("second", second);
        var issued = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        nuvem.onIssue = () -> {
            issued.countDown();
            await(proceed);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstResult = workers.submit(() -> service.reserve(NUVEM, "first"));
            try {
                await(issued);
                assertThat(workers.submit(() -> service.reserve(NUVEM, "second")).get(5, TimeUnit.SECONDS)
                        .status()).isEqualTo(DENIED);
            } finally {
                proceed.countDown();
            }
            assertThat(firstResult.get(5, TimeUnit.SECONDS).status()).isEqualTo(ISSUED);
        }
        assertThat(nuvem.rows.keySet()).containsExactly(first.key());
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void concurrentReplayUsesTheSameReservationAndTheSameProviderKey() throws Exception {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        var entered = new CountDownLatch(2);
        nuvem.onIssue = () -> {
            entered.countDown();
            await(entered);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> service.reserve(NUVEM, "proof"));
            var second = workers.submit(() -> service.reserve(NUVEM, "proof"));
            var result = first.get(5, TimeUnit.SECONDS);
            assertThat(result.status()).isEqualTo(ISSUED);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(result);
        }
        assertThat(nuvem.rows.keySet()).containsExactly(intent.key());
        assertThat(nuvem.coupons.keySet()).containsExactly(intent.key());
    }

    @Test
    void deniesInsufficientBalanceWrongCurrencyRevokedInstallationAndUnknownBuyer() {
        nuvem.proofs.put("large", intent(NUVEM, REQUEST, CART, BRL, "20"));
        nuvem.proofs.put("currency", intent(NUVEM, REQUEST, CART, Currency.getInstance("ARS"), "15"));
        nuvem.balance = money("19");
        assertThat(service.reserve(NUVEM, "large").status()).isEqualTo(DENIED);
        assertThat(service.reserve(NUVEM, "currency").status()).isEqualTo(DENIED);
        assertThat(service.reserve(NUVEM, "missing").status()).isEqualTo(DENIED);
        nuvem.balance = money("30");
        nuvem.active = false;
        assertThat(service.reserve(NUVEM, "large").status()).isEqualTo(DENIED);
        assertThat(nuvem.rows).isEmpty();
        assertThat(nuvem.issueCalls).hasValue(0);
    }

    @Test
    void rejectsAnAmountAboveTheCapAndAnySecondReservationForTheCart() {
        nuvem.proofs.put("over-cap", intent(NUVEM, REQUEST, CART, BRL, "20.01"));
        assertThat(service.reserve(NUVEM, "over-cap").status()).isEqualTo(DENIED);
        nuvem.proofs.put("valid", intent(NUVEM, REQUEST, CART, BRL, "20"));
        nuvem.proofs.put("different", intent(NUVEM, UUID.randomUUID(), CART, BRL, "5"));
        assertThat(service.reserve(NUVEM, "valid").status()).isEqualTo(ISSUED);
        assertThat(service.reserve(NUVEM, "different").status()).isEqualTo(DENIED);
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void timeoutAfterCreationKeepsTheHoldAndRetryReturnsTheOnlyCoupon() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        nuvem.proofs.put("competing", intent(NUVEM, UUID.randomUUID(), "cart-2", BRL, "20"));
        nuvem.timeout = true;

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(PENDING);
        assertThat(service.reserve(NUVEM, "competing").status()).isEqualTo(DENIED);
        assertThat(nuvem.rows.get(intent.key()).coupon()).isNull();
        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(ISSUED);
        assertThat(nuvem.coupons).hasSize(1);
        assertThat(nuvem.issueCalls).hasValue(2);
    }

    @Test
    void reconcilesAnInvalidResponseWithoutCreatingAnotherCoupon() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        nuvem.badResponse = true;

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(PENDING);
        assertThat(nuvem.rows.get(intent.key()).coupon()).isNull();
        assertThat(service.reconcile(intent.key()).status()).isEqualTo(ISSUED);
        assertThat(nuvem.coupons).hasSize(1);
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void definitiveFailureSealsTheRequestAndReleasesTheBalanceForAnotherCheckout() {
        nuvem.proofs.put("proof", intent(NUVEM, REQUEST, CART, BRL, "20"));
        nuvem.proofs.put("another", intent(NUVEM, UUID.randomUUID(), "cart-2", BRL, "20"));
        nuvem.decline = true;

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(DENIED);
        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(DENIED);
        nuvem.decline = false;
        assertThat(service.reserve(NUVEM, "another").status()).isEqualTo(ISSUED);
        assertThat(nuvem.coupons).hasSize(1);
    }

    @Test
    void cannotReturnACouponWhenTheReservationExpiresDuringIssue() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        nuvem.onIssue = () -> now = NOW.plusSeconds(86400);
        nuvem.canRetire = false;

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(PENDING);
        assertThat(nuvem.rows.get(intent.key()).closed()).isFalse();
        nuvem.canRetire = true;
        assertThat(service.reconcile(intent.key()).status()).isEqualTo(DENIED);
        assertThat(nuvem.rows.get(intent.key()).closed()).isTrue();
        assertThat(nuvem.coupons).isEmpty();
    }

    @Test
    void cannotReturnACouponWhenAttachReturnsAfterTheDeadline() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        nuvem.afterAttach = () -> now = NOW.plusSeconds(86400);

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(DENIED);
        assertThat(nuvem.coupons).isEmpty();
        assertThat(nuvem.rows.get(intent.key()).closed()).isTrue();
    }

    @Test
    void cannotReturnAnExistingCouponWhenReadReturnsAfterTheDeadline() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(ISSUED);
        nuvem.afterGet = () -> now = NOW.plusSeconds(86400);

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(DENIED);
        assertThat(nuvem.issueCalls).hasValue(1);
        assertThat(nuvem.coupons).isEmpty();
    }

    @Test
    void cannotReturnACouponAfterTheInstallationIsRevokedDuringIssue() {
        var intent = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("proof", intent);
        nuvem.onIssue = () -> nuvem.active = false;

        assertThat(service.reserve(NUVEM, "proof").status()).isEqualTo(DENIED);
        assertThat(nuvem.rows.get(intent.key()).closed()).isTrue();
        assertThat(nuvem.coupons).isEmpty();
    }

    @Test
    void sameExternalReferencesAndDuplicateRequestStayWithinTheirPlatform() {
        var nuvemIntent = intent(NUVEM, REQUEST, CART, BRL, "20");
        var shopIntent = intent(SHOPIFY, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("same-proof", nuvemIntent);
        shopify.proofs.put("same-proof", shopIntent);

        var first = service.reserve(NUVEM, "same-proof");
        var second = service.reserve(SHOPIFY, "same-proof");
        assertThat(first.status()).isEqualTo(ISSUED);
        assertThat(second.status()).isEqualTo(ISSUED);
        assertThat(first.coupon()).isNotEqualTo(second.coupon());
        assertThat(service.reserve(SHOPIFY, "same-proof")).isEqualTo(second);
        assertThat(service.reconcile(nuvemIntent.key())).isEqualTo(first);
        assertThat(nuvem.rows.keySet()).containsExactly(nuvemIntent.key());
        assertThat(shopify.rows.keySet()).containsExactly(shopIntent.key());
        assertThat(nuvem.issueCalls).hasValue(1);
        assertThat(shopify.issueCalls).hasValue(1);
    }

    @Test
    void leavingTheFeatureOffOrLackingTheCapabilityHasNoProviderSideEffects() {
        shopify.supported = false;
        var disabled = new CashbackCouponReservations(false, clock, Map.of(Kind.NUVEMSHOP, nuvem));
        assertThat(disabled.reserve(NUVEM, "proof").status()).isEqualTo(DISABLED);
        assertThat(service.reserve(SHOPIFY, "proof").status()).isEqualTo(UNAVAILABLE);
        assertThat(nuvem.verifications).hasValue(0);
        assertThat(shopify.verifications).hasValue(0);
        assertThat(nuvem.rows).isEmpty();
        assertThat(shopify.rows).isEmpty();
    }

    @Test
    void neverUsesAProofIssuedForAnotherPlatformStoreOrApp() {
        nuvem.proofs.put("wrong-platform", intent(SHOPIFY, REQUEST, CART, BRL, "20"));
        var anotherApp = new Shop(Kind.NUVEMSHOP, "722", "991");
        nuvem.proofs.put("wrong-app", intent(anotherApp, REQUEST, CART, BRL, "20"));
        var anotherStore = new Shop(Kind.NUVEMSHOP, "721", "992");
        nuvem.proofs.put("wrong-store", intent(anotherStore, REQUEST, CART, BRL, "20"));

        for (var proof : nuvem.proofs.keySet()) {
            assertThat(service.reserve(NUVEM, proof).status()).isEqualTo(DENIED);
        }
        assertThat(nuvem.rows).isEmpty();
        assertThat(nuvem.issueCalls).hasValue(0);
    }

    @Test
    void rejectsAnOldAmountAfterSubtotalFallsAndRequotesWithTheCurrentCeiling() {
        var stale = change(NUVEM, "80", "20", null, null, true);
        nuvem.cartProofs.put("stale-quote", stale);
        nuvem.widgetColor = "#123456";

        assertThat(service.requote(NUVEM, "stale-quote").orElseThrow())
                .isEqualTo(new CartQuote("cart-revision", BRL, money("30"), money("16"), "#123456"));
        assertThat(service.applyCart(NUVEM, "stale-quote").status()).isEqualTo(CHANGED);
        assertThat(nuvem.rows).isEmpty();
        assertThat(nuvem.coupons).isEmpty();
    }

    @Test
    void blocksBelowTheMinimumAndWhenDiscountsRemainIncompatible() {
        nuvem.cartProofs.put("minimum", change(NUVEM, "49.99", "8", null, null, true));
        nuvem.cartProofs.put("promotion", change(NUVEM, "150", "30", null, null, false));
        for (String proof : List.of("minimum", "promotion")) {
            assertThat(service.requote(NUVEM, proof).orElseThrow().applicable()).isZero();
            assertThat(service.applyCart(NUVEM, proof).status()).isEqualTo(CHANGED);
        }
        assertThat(nuvem.rows).isEmpty();
    }

    @Test
    void requoteRemovesAnAppliedCashbackCouponWhenAPromotionMakesItIncompatible() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        nuvem.cartProofs.put("incompatible",
                change(NUVEM, "150", "0", original.key(), issued.coupon(), false));

        var quote = service.requote(NUVEM, "incompatible").orElseThrow();

        assertThat(quote.applicable()).isZero();
        assertThat(nuvem.cartCoupon).isNull();
        assertThat(nuvem.coupons).isEmpty();
        assertThat(nuvem.rows.get(original.key()).closed()).isTrue();
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void keepsAnIncompatibleCouponHoldWhenRetirementIsUncertainAndRetriesSafely() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        nuvem.canRetire = false;
        nuvem.cartProofs.put("reduced", change(NUVEM, "40", "20", original.key(), issued.coupon(), true));

        assertThat(service.requote(NUVEM, "reduced").orElseThrow().applicable()).isZero();
        assertThat(service.applyCart(NUVEM, "reduced").status()).isEqualTo(PENDING);
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();
        assertThat(nuvem.coupons.keySet()).containsExactly(original.key());

        nuvem.canRetire = true;
        assertThat(service.applyCart(NUVEM, "reduced").status()).isEqualTo(CHANGED);
        assertThat(nuvem.rows.get(original.key()).closed()).isTrue();
        assertThat(nuvem.cartCoupon).isNull();
        assertThat(nuvem.coupons).isEmpty();
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void doesNotRetireAnUnrelatedCouponDuringRequoteEvenIfCashbackIsIncompatible() {
        nuvem.cartCoupon = "external-coupon";
        nuvem.cartProofs.put("incompatible",
                change(NUVEM, "150", "0", null, nuvem.cartCoupon, false));

        assertThat(service.requote(NUVEM, "incompatible").orElseThrow().applicable()).isZero();
        assertThat(service.applyCart(NUVEM, "incompatible").status()).isEqualTo(CHANGED);
        assertThat(nuvem.cartCoupon).isEqualTo("external-coupon");
        assertThat(nuvem.rows).isEmpty();
    }

    @Test
    void pausingHidesNewOffersAndPreservesAnExistingCompatibleCoupon() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        var replacement = change(NUVEM, "150", "30", original.key(), issued.coupon(), true);
        nuvem.cartProofs.put("replacement", replacement);
        nuvem.paused = true;

        assertThat(service.requote(NUVEM, "replacement")).isEmpty();
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(CHANGED);
        assertThat(nuvem.cartCoupon).isEqualTo(issued.coupon());
        assertThat(nuvem.rows.keySet()).containsExactly(original.key());
        assertThat(service.reserve(NUVEM, "original").status()).isEqualTo(ISSUED);

        nuvem.paused = false;
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        nuvem.paused = true;
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        assertThat(nuvem.issueCalls).hasValue(2);
    }

    @Test
    void resumesOnlyTheAdmittedReplacementWhilePausedAfterRetirementResponseIsLost() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        var replacement = change(NUVEM, "150", "30", original.key(), issued.coupon(), true);
        nuvem.cartProofs.put("replacement", replacement);
        nuvem.afterRetirement = () -> {
            nuvem.paused = true;
            throw new CouponUnavailable();
        };

        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(PENDING);
        assertThat(nuvem.cartCoupon).isNull();
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();

        nuvem.cartProofs.put("new", change(NUVEM, "150", "30", original.key(), issued.coupon(), true));
        assertThat(service.applyCart(NUVEM, "new").status()).isEqualTo(CHANGED);

        nuvem.inDebt = true;
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(CHANGED);
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();
        nuvem.inDebt = false;

        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        assertThat(nuvem.rows.get(original.key()).closed()).isTrue();
        assertThat(nuvem.coupons.keySet()).containsExactly(replacement.intent().key());
        assertThat(nuvem.issueCalls).hasValue(2);
    }

    @Test
    void pauseAfterAdmissionAndBeforeRetirementAllowsExactlyTheReplacementAlreadyInProgress() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        var replacement = change(NUVEM, "150", "30", original.key(), issued.coupon(), true);
        nuvem.cartProofs.put("replacement", replacement);
        nuvem.beforeRetirement = () -> nuvem.paused = true;

        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        assertThat(nuvem.paused).isTrue();
        assertThat(nuvem.rows.get(original.key()).closed()).isTrue();
        assertThat(nuvem.coupons.keySet()).containsExactly(replacement.intent().key());
        assertThat(nuvem.rows.values().stream().filter(reservation -> !reservation.closed()).map(Reservation::key))
                .containsExactly(replacement.intent().key());
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);

        nuvem.proofs.put("new", intent(NUVEM, UUID.randomUUID(), "another-cart", BRL, "10"));
        assertThat(service.reserve(NUVEM, "new").status()).isEqualTo(DENIED);
        assertThat(nuvem.issueCalls).hasValue(2);
    }

    @Test
    void debtAfterRequoteBlocksReplacementWithoutRetiringTheCurrentCoupon() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        nuvem.cartProofs.put("replacement", change(NUVEM, "150", "30", original.key(), issued.coupon(), true));

        assertThat(service.requote(NUVEM, "replacement").orElseThrow().applicable()).isEqualByComparingTo("30");
        nuvem.inDebt = true;

        assertThat(service.requote(NUVEM, "replacement")).isEmpty();
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(CHANGED);
        assertThat(nuvem.cartCoupon).isEqualTo(issued.coupon());
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void debtCommittedWhileReadingPreviousReservationPreservesCurrentCoupon() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        nuvem.cartProofs.put("replacement",
                change(NUVEM, "150", "30", original.key(), issued.coupon(), true));
        assertThat(service.requote(NUVEM, "replacement").orElseThrow().applicable()).isEqualByComparingTo("30");

        nuvem.afterGet = () -> nuvem.inDebt = true;
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(CHANGED);
        assertThat(nuvem.rows.keySet()).containsExactly(original.key());
        assertThat(nuvem.cartCoupon).isEqualTo(issued.coupon());
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void debtCommittedWhileReadingIncompatibleCouponPreventsItsRemovalDuringRequote() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        nuvem.cartProofs.put("reduced",
                change(NUVEM, "40", "0", original.key(), issued.coupon(), true));

        nuvem.afterGet = () -> nuvem.inDebt = true;
        assertThat(service.requote(NUVEM, "reduced")).isEmpty();
        assertThat(nuvem.cartCoupon).isEqualTo(issued.coupon());
        assertThat(nuvem.coupons.keySet()).containsExactly(original.key());
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();
    }

    @Test
    void replacesThePriorDiscountAndReservationAfterAnIncreaseWithoutDuplicatingOnRetry() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();

        var updated = change(NUVEM, "150", "30", original.key(), issued.coupon(), true);
        nuvem.cartProofs.put("replacement", updated);
        assertThat(service.requote(NUVEM, "replacement").orElseThrow().applicable()).isEqualByComparingTo("30");
        assertThat(nuvem.coupons.keySet()).containsExactly(original.key());

        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(APPLIED);
        assertThat(nuvem.rows.values().stream().filter(row -> !row.closed()).map(Reservation::key))
                .containsExactly(updated.intent().key());
        assertThat(nuvem.coupons.keySet()).containsExactly(updated.intent().key());
        assertThat(nuvem.applied).containsExactly(updated.intent().key());
        assertThat(nuvem.issueCalls).hasValue(2);
    }

    @Test
    void permitsOnlyOneReplacementWhenTwoApprovalsCompeteForTheSameCart() throws Exception {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        var first = change(NUVEM, "150", "30", original.key(), issued.coupon(), true);
        var second = change(NUVEM, "150", "30", original.key(), issued.coupon(), true);
        nuvem.cartProofs.put("first", first);
        nuvem.cartProofs.put("second", second);
        var issuing = new CountDownLatch(1);
        var continueIssuing = new CountDownLatch(1);
        nuvem.onIssue = () -> {
            issuing.countDown();
            await(continueIssuing);
        };

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = workers.submit(() -> service.applyCart(NUVEM, "first"));
            try {
                await(issuing);
                assertThat(workers.submit(() -> service.applyCart(NUVEM, "second")).get(5, TimeUnit.SECONDS)
                        .status()).isEqualTo(CHANGED);
            } finally {
                continueIssuing.countDown();
            }
            assertThat(pending.get(5, TimeUnit.SECONDS).status()).isEqualTo(APPLIED);
        }
        assertThat(nuvem.coupons.keySet()).containsExactly(first.intent().key());
        assertThat(nuvem.applied).containsExactly(first.intent().key());
        assertThat(nuvem.cartCoupon).isNotEqualTo(issued.coupon());
    }

    @Test
    void doesNotReleaseThePriorHoldWhenRetirementIsUncertain() {
        var original = intent(NUVEM, REQUEST, CART, BRL, "20");
        nuvem.proofs.put("original", original);
        var issued = service.reserve(NUVEM, "original");
        nuvem.cartCoupon = issued.coupon();
        nuvem.canRetire = false;
        nuvem.cartProofs.put("replacement", change(NUVEM, "150", "30", original.key(), issued.coupon(), true));

        assertThat(service.applyCart(NUVEM, "replacement").status()).isEqualTo(PENDING);
        assertThat(nuvem.rows.get(original.key()).closed()).isFalse();
        assertThat(nuvem.coupons.keySet()).containsExactly(original.key());
        assertThat(nuvem.issueCalls).hasValue(1);
    }

    @Test
    void rejectsAChangedRevisionDuringIssuanceAndReleasesOnlyTheUnappliedHold() {
        var cart = change(NUVEM, "150", "30", null, null, true);
        nuvem.cartProofs.put("quote", cart);
        nuvem.onIssue = () -> nuvem.cartRevision = "another-revision";

        assertThat(service.applyCart(NUVEM, "quote").status()).isEqualTo(CHANGED);
        assertThat(nuvem.applied).isEmpty();
        assertThat(nuvem.rows.get(cart.intent().key()).closed()).isTrue();
        assertThat(nuvem.coupons).isEmpty();
    }

    @Test
    void disablesRecalculationWithTheFeatureOffAndKeepsTheSyntheticShopifyIsolated() {
        var cart = change(SHOPIFY, "150", "30", null, null, true);
        shopify.cartProofs.put("quote", cart);
        var disabled = new CashbackCouponReservations(false, clock, Map.of(Kind.SHOPIFY, shopify));
        assertThat(disabled.requote(SHOPIFY, "quote")).isEmpty();
        assertThat(disabled.applyCart(SHOPIFY, "quote").status()).isEqualTo(DISABLED);
        assertThat(service.applyCart(NUVEM, "quote").status()).isEqualTo(CHANGED);
        assertThat(service.applyCart(SHOPIFY, "quote").status()).isEqualTo(APPLIED);
        assertThat(nuvem.rows).isEmpty();
        assertThat(shopify.applied).containsExactly(cart.intent().key());
    }

    private static CartChange change(Shop shop, String subtotal, String amount, Key previous,
            String coupon, boolean compatible) {
        var intent = new Intent(new Key(shop, 7, UUID.randomUUID()), "buyer", CART, "session", BRL,
                money(subtotal), money(amount));
        var amounts = new CashbackCalculation.Amounts(BRL, money(subtotal).add(money("9")), money("9"),
                money("15"), money("2"), CashbackCalculation.Redemption.NONE_CONFIRMED);
        return new CartChange(intent, "cart-revision", coupon, previous, amounts, RULE, money("30"), compatible);
    }

    private static Intent intent(Shop shop, UUID request, String cart, Currency currency, String discount) {
        return new Intent(new Key(shop, 7, request), "buyer", cart, "session", currency, money("100"), money(discount));
    }

    private static BigDecimal money(String value) {
        return new BigDecimal(value).setScale(2);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static final class FakePlatform implements CartPlatform, Store {
        private final Shop shop;
        private final Map<String, Intent> proofs = new HashMap<>();
        private final Map<String, CartChange> cartProofs = new HashMap<>();
        private record Admission(Key previous, String buyer, String cart, String session, Currency currency, BigDecimal amount) {}

        private final Map<Key, Admission> admissions = new HashMap<>();
        private final Map<Key, Key> retirements = new HashMap<>();
        private final Set<Key> applied = new HashSet<>();
        private String cartRevision = "cart-revision";
        private String cartCoupon;
        private final Map<Key, Reservation> rows = new HashMap<>();
        private final Map<Key, Issued> coupons = new HashMap<>();
        private final AtomicInteger issueCalls = new AtomicInteger();
        private final AtomicInteger verifications = new AtomicInteger();
        private final Supplier<Instant> time;
        private BigDecimal balance;
        private boolean active = true;
        private boolean inDebt;
        private boolean paused;
        private boolean supported = true;
        private boolean timeout;
        private boolean badResponse;
        private boolean decline;
        private boolean canRetire = true;
        private Runnable onIssue = () -> {};
        private Runnable beforeRetirement = () -> {};
        private Runnable afterRetirement = () -> {};
        private Runnable afterGet = () -> {};
        private Runnable afterAttach = () -> {};

        FakePlatform(Shop shop, String balance, Supplier<Instant> time) {
            this.shop = shop;
            this.balance = money(balance);
            this.time = time;
        }

        @Override public boolean supports(Shop requested) { return supported && shop.equals(requested); }
        @Override public Store store() { return this; }
        String widgetColor;

        @Override public String widgetColor(Key key) { return widgetColor; }
        @Override public boolean widgetPaused(Key key) { return paused; }

        @Override
        public Optional<Intent> verify(Shop shop, String checkoutProof) {
            verifications.incrementAndGet();
            return Optional.ofNullable(proofs.get(checkoutProof));
        }

        @Override
        public Optional<CartChange> verifyCart(Shop shop, String proof) {
            return Optional.ofNullable(cartProofs.get(proof))
                    .filter(cart -> cartRevision.equals(cart.revision()));
        }

        @Override
        public synchronized boolean retireForCart(CartChange cart) {
            beforeRetirement.run();
            if (cart.previous().equals(retirements.get(cart.intent().key()))) {
                return true;
            }
            if (!cartRevision.equals(cart.revision()) || !Objects.equals(cartCoupon, cart.expectedCoupon())
                    || !retire(cart.previous())) {
                return false;
            }
            cartCoupon = null;
            retirements.put(cart.intent().key(), cart.previous());
            afterRetirement.run();
            return true;
        }

        @Override
        public synchronized CartApplication applyCurrent(CartChange cart, String coupon, Terms terms) {
            if (applied.contains(cart.intent().key())) {
                return CartApplication.APPLIED;
            }
            String expected = cart.previous() == null ? cart.expectedCoupon() : null;
            if (!cartRevision.equals(cart.revision()) || !Objects.equals(cartCoupon, expected)
                    || cart.intent().eligibleBase().compareTo(terms.minimumBase()) < 0) {
                return CartApplication.CHANGED;
            }
            cartCoupon = coupon;
            applied.add(cart.intent().key());
            return CartApplication.APPLIED;
        }

        @Override
        public Issue issue(Key key, Terms terms) {
            issueCalls.incrementAndGet();
            onIssue.run();
            if (decline) {
                return new NoCoupon();
            }
            Issued issued;
            synchronized (coupons) {
                issued = coupons.computeIfAbsent(key, ignored -> new Issued(shop.platform().name() + "-" + key.request(), terms));
            }
            if (timeout) {
                timeout = false;
                throw new CouponUnavailable();
            }
            return badResponse ? new Issued("", terms) : issued;
        }

        @Override
        public Issue lookup(Key key) {
            return coupons.containsKey(key) ? coupons.get(key) : new Unknown();
        }

        @Override
        public boolean retire(Key key) {
            if (canRetire) {
                coupons.remove(key);
            }
            return canRetire;
        }

        @Override
        public boolean canRedeem(Intent intent) {
            return active && !inDebt;
        }

        @Override
        public synchronized Retirement retireForReplacement(Intent intent, Key previous, BooleanSupplier retireCoupon) {
            if (!canRedeem(intent)) {
                return Retirement.BLOCKED;
            }
            if (!retireCoupon.getAsBoolean()) {
                return Retirement.PENDING;
            }
            close(previous);
            return Retirement.RETIRED;
        }

        @Override
        public Optional<Quote> quote(Intent intent) {
            return Optional.of(new Quote(intent.currency(), balance,
                    CashbackCalculation.redemptionCeiling(RULE, intent.currency(), intent.eligibleBase(), balance)));
        }

        @Override
        public synchronized Optional<Reservation> prepare(Intent intent) {
            return prepare(intent, false);
        }

        @Override
        public synchronized Optional<ReservationPreparation> admitReplacement(Intent intent, Key previous) {
            var wanted = new Admission(previous, intent.buyer(), intent.cart(), intent.session(), intent.currency(), intent.requested());
            var existing = admissions.get(intent.key());
            if (!canRedeem(intent) || (existing == null ? paused : !existing.equals(wanted))) {
                return Optional.empty();
            }
            admissions.putIfAbsent(intent.key(), wanted);
            return Optional.of(() -> prepare(intent, true));
        }

        private synchronized Optional<Reservation> prepare(Intent intent, boolean admitted) {
            if (!canRedeem(intent)) {
                return Optional.empty();
            }
            var current = rows.get(intent.key());
            if (current != null) {
                return Optional.of(current).filter(intent::matches);
            }
            if ((paused && !admitted) || rows.values().stream().anyMatch(row -> !row.closed() && row.terms().cart().equals(intent.cart()))) {
                return Optional.empty();
            }
            BigDecimal reserved = rows.values().stream().filter(row -> !row.closed())
                    .map(row -> row.terms().discount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            return CashbackCouponReservations.plan(intent, RULE, time.get(),
                    List.of(new Credit(1, balance.subtract(reserved), NOW.plusSeconds(172800)))).map(plan -> {
                        var reservation = new Reservation(intent.key(), plan.terms(), null, false);
                        rows.put(intent.key(), reservation);
                        return reservation;
                    });
        }

        @Override
        public synchronized Optional<Current> get(Key key) {
            var current = Optional.ofNullable(rows.get(key)).map(row ->
                    new Current(row, active && !inDebt && !row.closed() && row.terms().expiresAt().isAfter(time.get())));
            afterGet.run();
            return current;
        }

        @Override
        public synchronized boolean attach(Key key, String coupon) {
            return get(key).filter(Current::usable).map(current -> {
                if (current.reservation().coupon() != null) {
                    return current.reservation().coupon().equals(coupon);
                }
                rows.put(key, new Reservation(key, current.reservation().terms(), coupon, false));
                afterAttach.run();
                return true;
            }).orElse(false);
        }

        @Override
        public synchronized void close(Key key) {
            rows.computeIfPresent(key, (ignored, row) -> new Reservation(key, row.terms(), row.coupon(), true));
        }
    }
}
