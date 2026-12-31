package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Credit;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Intent;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Quote;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Retirement;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Closed;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Paid;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

class NuvemshopCashbackReservationStoreTest {
    private static final String APP = "721";
    private static final long SHOP = 991;
    private static final long GENERATION = 7;
    private static final long BUYER = 80;
    private static final UUID REQUEST = UUID.fromString("df43186c-0513-451a-91bb-696e9f572828");
    private static final Key KEY = new Key(new Shop(Kind.NUVEMSHOP, APP, "991"), GENERATION, REQUEST);
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(1800);
    private static final LocalDateTime TIME = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.ofInstant(EXPIRES, ZoneOffset.UTC);
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Intent INTENT = new Intent(KEY, "80", "cart", "session", BRL, amount("100"), amount("20"));
    private static final String BALANCE = "c.remaining_amount - COALESCE";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackRules rules = mock(CashbackRules.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionStatus tx = mock(TransactionStatus.class);
    private final AtomicReference<Instant> time = new AtomicReference<>(NOW);
    private final Clock clock = mock(Clock.class);
    private final CashbackEntitlements entitlements = mock(CashbackEntitlements.class);
    private final NuvemshopCashbackReservationStore store =
            new NuvemshopCashbackReservationStore(db, rules, APP, clock, manager, entitlements);

    @BeforeEach
    void transaction() {
        when(manager.getTransaction(any())).thenReturn(tx);
        when(clock.instant()).thenAnswer(ignored -> time.get());
        when(entitlements.allows(any(), any(Long.class), any())).thenReturn(true);
    }

    @Test
    void locksInstallationAndCreditsAndCommitsTheReservationWithItsAllocations() {
        activeInstallation();
        available(amount("20"));

        var reservation = store.prepare(INTENT).orElseThrow();
        assertThat(reservation.terms().expiresAt()).isEqualTo(EXPIRES);
        assertThat(reservation.terms().minimumBase()).isEqualByComparingTo("100");
        InOrder calls = inOrder(db, manager);
        calls.verify(manager).getTransaction(argThat(def ->
                def.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW
                        && def.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
        calls.verify(db).query(argThat(sql -> sql.contains("FROM cashback_installations") && sql.contains("FOR UPDATE")),
                anyMapper(), eq(APP), eq(SHOP));
        calls.verify(db).query(argThat(sql -> sql.contains(BALANCE) && sql.contains("FOR UPDATE")
                        && sql.contains("r.coupon_closed_at IS NULL") && sql.contains("a.credit_order_id = c.order_id")),
                anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(BUYER), eq("BRL"), eq(TIME));
        calls.verify(db).update(contains("INSERT INTO cashback_redemptions"), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()), eq(BUYER), eq("BRL"), any(byte[].class), any(byte[].class),
                eq(amount("20")), eq(amount("100")), eq(EXPIRES_AT));
        calls.verify(db).update(contains("INSERT INTO cashback_redemption_allocations"), eq(APP), eq(SHOP),
                eq(GENERATION), eq(REQUEST.toString()), eq(82L), eq(amount("20")));
        calls.verify(manager).commit(tx);
    }

    @Test
    void blocksQuoteAndReservationForDebtFromAnyGenerationOrCurrencyBeforeReadingCredits() {
        activeInstallation();
        when(db.query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER)))
                .thenReturn(List.of("ARS"));

        assertThat(store.quote(INTENT)).isEmpty();
        assertThat(store.prepare(INTENT)).isEmpty();
        var calls = inOrder(db);
        for (int attempt = 0; attempt < 2; attempt++) {
            calls.verify(db).query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP));
            calls.verify(db).query(argThat(sql -> sql.contains("GROUP BY currency HAVING SUM(amount) > 0")
                            && !sql.contains("generation")), anyMapper(), eq(APP), eq(SHOP), eq(BUYER));
        }
        verify(db, never()).query(contains(BALANCE), anyMapper(), any(Object[].class));
        verify(db, never()).update(contains("INSERT INTO cashback_redemptions"), any(Object[].class));
        verifyNoInteractions(rules);
    }

    @Test
    void withoutActiveEntitlementNoNewRedemptionIsEligible() {
        activeInstallation();
        when(entitlements.allows(APP, SHOP, NOW)).thenReturn(false);

        assertThat(store.canRedeem(INTENT)).isFalse();
        assertThat(store.quote(INTENT)).isEmpty();
        assertThat(store.prepare(INTENT)).isEmpty();
        verify(db, never()).query(contains(BALANCE), anyMapper(), any(Object[].class));
        verify(db, never()).update(contains("INSERT INTO cashback_redemptions"), any(Object[].class));
    }

    @Test
    void checksTheActiveInstallationAndDebtBeforeAllowingCartRecalculation() {
        activeInstallation();
        when(db.query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER)))
                .thenReturn(List.of("ARS"), List.of());

        assertThat(store.canRedeem(INTENT)).isFalse();
        assertThat(store.canRedeem(INTENT)).isTrue();
        var calls = inOrder(db);
        for (int attempt = 0; attempt < 2; attempt++) {
            calls.verify(db).query(argThat(sql -> sql.contains("FROM cashback_installations") && sql.contains("FOR UPDATE")),
                    anyMapper(), eq(APP), eq(SHOP));
            calls.verify(db).query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER));
        }
        verifyNoInteractions(rules);
    }

    @Test
    void refusesToContactTheProviderOrReleaseTheOldReservationWhenDebtExists() {
        activeInstallation();
        var provider = mock(BooleanSupplier.class);
        var previous = new Key(KEY.shop(), GENERATION, UUID.randomUUID());
        when(db.query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER)))
                .thenReturn(List.of("ARS"));

        assertThat(store.retireForReplacement(INTENT, previous, provider)).isEqualTo(Retirement.BLOCKED);
        verifyNoInteractions(provider);
        verify(db, never()).update(contains("SET coupon_closed_at"), any(Object[].class));
    }

    @Test
    void checksDebtAndKeepsTheInstallationLockThroughRetirementAndRelease() {
        activeInstallation();
        var provider = mock(BooleanSupplier.class);
        when(provider.getAsBoolean()).thenReturn(true);
        var previous = new Key(KEY.shop(), GENERATION, UUID.randomUUID());

        assertThat(store.retireForReplacement(INTENT, previous, provider)).isEqualTo(Retirement.RETIRED);
        InOrder calls = inOrder(manager, db, provider);
        calls.verify(manager).getTransaction(any());
        calls.verify(db).query(argThat(sql -> sql.contains("FROM cashback_installations") && sql.contains("FOR UPDATE")),
                anyMapper(), eq(APP), eq(SHOP));
        calls.verify(db).query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER));
        calls.verify(provider).getAsBoolean();
        calls.verify(db).update(contains("SET coupon_closed_at"), eq(TIME), eq(APP), eq(SHOP), eq(GENERATION),
                eq(previous.request().toString()));
        calls.verify(manager).commit(tx);
    }

    @Test
    void rechecksDebtAfterQuoteAndAllowsReservationAfterTheDebtIsOffset() {
        activeInstallation();
        available(amount("30"));
        when(db.query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER)))
                .thenReturn(List.of(), List.of("BRL"), List.of());

        assertThat(store.quote(INTENT)).contains(new Quote(BRL, amount("30"), amount("20")));
        assertThat(store.prepare(INTENT)).isEmpty();
        assertThat(store.prepare(INTENT)).isPresent();
    }

    @Test
    void debtPreventsReusingOrAttachingAnExistingReservation() throws SQLException {
        activeInstallation();
        storedReservation("RESERVED", "coupon", NOW);
        when(db.query(contains("FROM cashback_debt_movements"), anyMapper(), eq(APP), eq(SHOP), eq(BUYER)))
                .thenReturn(List.of("BRL"));

        assertThat(store.prepare(INTENT)).isEmpty();
        assertThat(store.get(KEY).orElseThrow().usable()).isFalse();
        assertThat(store.attach(KEY, "coupon")).isFalse();
        verify(db, never()).update(contains("SET coupon_reference"), any(Object[].class));
    }

    @Test
    void pausedWidgetHidesAnInitialQuoteWithoutReadingOrReservingCredit() {
        activeInstallation();
        when(db.query(contains("widget_paused_generation = generation"), anyMapper(), eq(APP), eq(SHOP), eq(GENERATION)))
                .thenReturn(List.of(true));

        assertThat(store.quote(INTENT)).isEmpty();
        verify(db, never()).query(contains(BALANCE), anyMapper(), any(Object[].class));
        verify(db, never()).update(contains("INSERT INTO cashback_redemptions"), any(Object[].class));
    }

    @Test
    void commitsAnAdmissionBeforeRetirementAndOnlyResumesTheMatchingReplacement() {
        activeInstallation();
        available(amount("20"));
        var previous = new Key(KEY.shop(), GENERATION, UUID.randomUUID());
        var cart = "cart".getBytes(StandardCharsets.UTF_8);
        var session = "session".getBytes(StandardCharsets.UTF_8);
        String admissions = "FROM cashback_replacement_admissions";
        String insert = "INSERT INTO cashback_replacement_admissions";
        when(db.query(contains(admissions), anyMapper(), eq(previous.request().toString()), eq(BUYER), eq(cart),
                eq(session), eq("BRL"), eq(amount("20")), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString())))
                .thenReturn(List.of(), List.of(true));
        when(db.update(contains(insert), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()),
                eq(previous.request().toString()), eq(BUYER), eq(cart), eq(session), eq("BRL"), eq(amount("20"))))
                .thenReturn(1);
        when(db.query(contains("widget_paused_generation = generation"), anyMapper(), eq(APP), eq(SHOP), eq(GENERATION)))
                .thenReturn(List.of(), List.of(true));

        assertThat(store.admitReplacement(INTENT, previous)).isPresent();
        var order = inOrder(db, manager);
        order.verify(db).query(argThat(sql -> sql.contains("FROM cashback_installations") && sql.contains("FOR UPDATE")),
                anyMapper(), eq(APP), eq(SHOP));
        order.verify(db).query(contains("widget_paused_generation = generation"), anyMapper(), eq(APP), eq(SHOP), eq(GENERATION));
        order.verify(db).update(contains(insert), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()),
                eq(previous.request().toString()), eq(BUYER), eq(cart), eq(session), eq("BRL"), eq(amount("20")));
        order.verify(manager).commit(tx);

        assertThat(store.prepare(INTENT)).isEmpty();
        var resumed = store.admitReplacement(INTENT, previous).orElseThrow();
        assertThat(resumed.prepare()).isPresent();
        verify(db).update(contains(insert), any(Object[].class));

        var modified = new Intent(KEY, "80", "cart", "session", BRL, amount("100"), amount("10"));
        when(db.query(contains(admissions), anyMapper(), eq(previous.request().toString()), eq(BUYER), eq(cart),
                eq(session), eq("BRL"), eq(amount("10")), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString())))
                .thenReturn(List.of(false));
        assertThat(store.admitReplacement(modified, previous)).isEmpty();

        when(db.query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP))).thenReturn(List.of(false));
        assertThat(store.admitReplacement(INTENT, previous)).isEmpty();
        assertThat(resumed.prepare()).isEmpty();
    }

    @Test
    void rollsBackIfAllocationsCannotBePersisted() {
        activeInstallation();
        available(amount("20"));
        when(db.update(contains("INSERT INTO cashback_redemption_allocations"), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()), eq(82L), eq(amount("20"))))
                .thenThrow(new DataAccessResourceFailureException("interrupted"));

        assertThatThrownBy(() -> store.prepare(INTENT)).isInstanceOf(DataAccessResourceFailureException.class);
        verify(manager).rollback(tx);
        verify(manager, never()).commit(tx);
    }

    @Test
    void refusesAnInstallationFromAnotherPlatformOrAppBeforeOpeningATransaction() {
        for (var shop : List.of(new Shop(Kind.SHOPIFY, APP, "991"), new Shop(Kind.NUVEMSHOP, "722", "991"))) {
            var intent = new Intent(new Key(shop, GENERATION, REQUEST), "80", "cart", "session", BRL,
                    amount("100"), amount("20"));
            assertThat(store.prepare(intent)).isEmpty();
        }
        verifyNoInteractions(db, rules);
        verify(manager, never()).getTransaction(any());
    }

    @Test
    void refusesARevokedOrSupersededGenerationBeforeReadingCredits() {
        when(db.query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP)))
                .thenReturn(List.of(false));
        assertThat(store.prepare(INTENT)).isEmpty();
        verify(db, never()).query(contains(BALANCE), anyMapper(), any(Object[].class));
        verifyNoInteractions(rules);
    }

    @Test
    void usesTheRemainingBalanceAfterHoldsWithoutWritingAPartialAllocation() {
        activeInstallation();
        available(amount("19.99"));
        assertThat(store.prepare(INTENT)).isEmpty();
        verify(db, never()).update(contains("INSERT INTO cashback_redemptions"), any(Object[].class));
        verify(db, never()).update(contains("INSERT INTO cashback_redemption_allocations"), any(Object[].class));
    }

    @Test
    void attachesAnIssuedCouponOnlyIfTheReservationIsStillValidAfterTheRowLock() throws SQLException {
        activeInstallation();
        storedReservation("RESERVED", null, EXPIRES);

        assertThat(store.attach(KEY, "coupon")).isFalse();
        verify(db, never()).update(contains("SET coupon_reference"), any(Object[].class));
    }

    @Test
    void checksAnExistingCouponsExpiryAfterTheRowLockOnReplay() throws SQLException {
        activeInstallation();
        storedReservation("RESERVED", "coupon", EXPIRES);

        var current = store.get(KEY).orElseThrow();
        assertThat(current.reservation().coupon()).isEqualTo("coupon");
        assertThat(current.usable()).isFalse();
    }

    @Test
    void invalidatedReservationCanBeReconciledAndNeverExposesTheCoupon() throws SQLException {
        activeInstallation();
        storedReservation("INVALIDATED", "coupon", NOW);

        var current = store.get(KEY).orElseThrow();
        assertThat(current.usable()).isFalse();
        assertThat(current.reservation().closed()).isFalse();
    }

    @Test
    void consumesFefoAllocationsOnceForATimelyPaymentConfirmedAfterExpiration() throws SQLException {
        activeInstallation();
        var payment = payment("coupon", EXPIRES.minusSeconds(1));
        var paidAt = LocalDateTime.ofInstant(payment.paidAt(), ZoneOffset.UTC);
        var observedAt = EXPIRES.plusSeconds(3600);
        storedReservation("RESERVED", "coupon", observedAt);
        var older = debitRow(90, "12", "12");
        var newer = debitRow(82, "8", "16");
        when(db.query(argThat(sql -> sql != null && sql.contains("ORDER BY c.expires_at, c.order_id FOR UPDATE")),
                anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()), eq(BUYER), eq("BRL"),
                eq(paidAt), eq(paidAt))).thenAnswer(call -> {
                    RowMapper<?> mapper = call.getArgument(1);
                    return List.of(mapper.mapRow(older, 0), mapper.mapRow(newer, 1));
                });
        when(db.update(contains("remaining_amount = remaining_amount - ?"), any(BigDecimal.class),
                eq(APP), eq(SHOP), eq(GENERATION), any(Long.class), any(BigDecimal.class))).thenReturn(1);
        var observed = LocalDateTime.ofInstant(observedAt, ZoneOffset.UTC);
        when(db.update(contains("SET state = 'CONSUMED'"), eq(211L), eq(amount("80")), eq(true),
                eq(observed), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()))).thenReturn(1);

        assertThat(store.consume(payment, observedAt)).isEqualTo(CONSUMED);
        InOrder calls = inOrder(db, manager);
        calls.verify(db).query(argThat(sql -> sql != null && sql.contains("FROM cashback_installations")
                && sql.contains("FOR UPDATE")), anyMapper(), eq(APP), eq(SHOP));
        calls.verify(db).update(contains("remaining_amount = remaining_amount - ?"),
                eq(amount("12")), eq(APP), eq(SHOP), eq(GENERATION), eq(90L), eq(amount("12")));
        calls.verify(db).update(contains("remaining_amount = remaining_amount - ?"),
                eq(amount("8")), eq(APP), eq(SHOP), eq(GENERATION), eq(82L), eq(amount("8")));
        calls.verify(db).update(contains("SET state = 'CONSUMED'"), eq(211L), eq(amount("80")), eq(true),
                eq(observed), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()));
        calls.verify(manager).commit(tx);

        storedReservation("CONSUMED", "coupon", observedAt);
        assertThat(store.consume(payment, observedAt)).isEqualTo(ALREADY_SETTLED);
        verify(db).update(contains("SET state = 'CONSUMED'"), eq(211L), eq(amount("80")), eq(true),
                eq(observed), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()));
    }

    @Test
    void concurrentPaymentConfirmationsSerializeAndOnlyOneDebitsTheCredit() throws Exception {
        activeInstallation();
        var lock = new ReentrantLock();
        var updating = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var state = new AtomicReference<>("RESERVED");
        storedReservation(state, "coupon", NOW);
        when(manager.getTransaction(any())).thenAnswer(ignored -> { lock.lock(); return tx; });
        doAnswer(ignored -> { lock.unlock(); return null; }).when(manager).commit(tx);
        doAnswer(ignored -> { lock.unlock(); return null; }).when(manager).rollback(tx);

        var credit = debitRow(90, "20", "30");
        when(db.query(contains("ORDER BY c.expires_at, c.order_id FOR UPDATE"),
                anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()), eq(BUYER), eq("BRL"),
                eq(TIME), eq(TIME))).thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(credit, 0)));
        when(db.update(contains("remaining_amount = remaining_amount - ?"), eq(amount("20")),
                eq(APP), eq(SHOP), eq(GENERATION), eq(90L), eq(amount("20")))).thenAnswer(ignored -> {
                    updating.countDown();
                    assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();
                    return 1;
                });
        when(db.update(contains("SET state = 'CONSUMED'"), eq(211L), eq(amount("80")), eq(true),
                eq(TIME), eq(APP), eq(SHOP), eq(GENERATION), eq(REQUEST.toString()))).thenAnswer(ignored -> {
                    state.set("CONSUMED");
                    return 1;
                });
        var payment = payment("coupon", NOW);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> store.consume(payment, NOW));
            assertThat(updating.await(5, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> {
                secondStarted.countDown();
                return store.consume(payment, NOW);
            });
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(CONSUMED);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(ALREADY_SETTLED);
        }
        verify(db).update(contains("remaining_amount = remaining_amount - ?"), eq(amount("20")),
                eq(APP), eq(SHOP), eq(GENERATION), eq(90L), eq(amount("20")));
    }

    @Test
    void refusesWrongCouponExpiredPaymentAndAnOrderAlreadyLinkedElsewhere() throws SQLException {
        activeInstallation();
        storedReservation("RESERVED", "coupon", NOW);
        var observation = EXPIRES.plusSeconds(1);
        assertThat(store.consume(payment("other", NOW), observation)).isEqualTo(REVIEW);
        assertThat(store.consume(payment("coupon", EXPIRES), observation)).isEqualTo(REVIEW);
        when(db.query(contains("order_id = ? AND reservation_id <> ?"), anyMapper(),
                eq(APP), eq(SHOP), eq(GENERATION), eq(211L), eq(REQUEST.toString())))
                .thenReturn(List.of("another-reservation"));
        assertThat(store.consume(payment("coupon", NOW), observation)).isEqualTo(REVIEW);
        verify(db, never()).update(contains("UPDATE cashback_credits"), any(Object[].class));
    }

    @Test
    void releasesASealedAbandonedReservationWithoutRestoringOrDebitingCredit() throws SQLException {
        storedReservation("INVALIDATED", "coupon", NOW);
        when(db.update(contains("SET coupon_closed_at"), eq(TIME), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()))).thenReturn(1);
        assertThat(store.release(new Closed(KEY, "other"))).isEqualTo(REVIEW);
        assertThat(store.release(new Closed(KEY, "coupon"))).isEqualTo(RELEASED);
        storedReservation("RELEASED", "coupon", NOW);
        assertThat(store.release(new Closed(KEY, "coupon"))).isEqualTo(ALREADY_SETTLED);
        verify(db).update(contains("SET coupon_closed_at"), eq(TIME), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()));
        verify(db, never()).update(contains("UPDATE cashback_credits"), any(Object[].class));
    }

    @Test
    void refusesDebitForARevokedGenerationAndClosureFromAnotherPlatform() {
        when(db.query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP)))
                .thenReturn(List.of(false));
        assertThat(store.consume(payment("coupon", NOW), NOW)).isEqualTo(REVIEW);
        var other = new Key(new Shop(Kind.SHOPIFY, APP, "991"), GENERATION, REQUEST);
        assertThat(store.release(new Closed(other, "coupon"))).isEqualTo(UNAVAILABLE);
        verify(db, never()).query(contains("SELECT customer_id, checkout_cart"), anyMapper(), any(Object[].class));
    }

    @Test
    void findsAndClosesTheOriginalReservationAfterReinstallation() throws SQLException {
        var newGeneration = new Key(KEY.shop(), GENERATION + 1, REQUEST);
        when(db.query(argThat(sql -> sql.contains("SELECT r.reservation_id")
                        && !sql.contains("cashback_installations") && sql.contains("r.generation = ?")),
                anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(TIME), eq(""), eq(10)))
                .thenReturn(List.of(KEY));
        storedReservation("INVALIDATED", "coupon", NOW);
        when(db.update(contains("SET coupon_closed_at"), eq(TIME), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()))).thenReturn(1);

        assertThat(store.expired(KEY.shop(), GENERATION, NOW, null, 10)).containsExactly(KEY);
        assertThat(store.release(new Closed(newGeneration, "coupon"))).isEqualTo(REVIEW);
        assertThat(store.release(new Closed(KEY, "coupon"))).isEqualTo(RELEASED);
        verify(db, never()).query(contains("FROM cashback_installations"), anyMapper(), any(Object[].class));
        verify(db, never()).update(contains("SET coupon_closed_at"), eq(TIME), eq(APP), eq(SHOP),
                eq(GENERATION + 1), eq(REQUEST.toString()));
        verify(db, never()).update(contains("UPDATE cashback_credits"), any(Object[].class));
    }

    private static Paid payment(String coupon, Instant paidAt) {
        return new Paid(KEY, "211", "80", "cart", "session", coupon, BRL, amount("100"), amount("20"),
                amount("80"), true, paidAt);
    }

    private static ResultSet debitRow(long order, String debit, String remaining) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("credit_order_id")).thenReturn(order);
        when(row.getBigDecimal("amount")).thenReturn(amount(debit));
        when(row.getBigDecimal("remaining_amount")).thenReturn(amount(remaining));
        return row;
    }

    private void storedReservation(String state, String coupon, Instant afterWait) throws SQLException {
        storedReservation(new AtomicReference<>(state), coupon, afterWait);
    }

    private void storedReservation(AtomicReference<String> state, String coupon, Instant afterWait) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("customer_id")).thenReturn(BUYER);
        when(row.getBytes("checkout_cart")).thenReturn("cart".getBytes(StandardCharsets.UTF_8));
        when(row.getBytes("checkout_session")).thenReturn("session".getBytes(StandardCharsets.UTF_8));
        when(row.getString("currency")).thenReturn("BRL");
        when(row.getBigDecimal("discount_amount")).thenReturn(amount("20"));
        when(row.getBigDecimal("minimum_products")).thenReturn(amount("100"));
        when(row.getObject("coupon_expires_at", LocalDateTime.class)).thenReturn(EXPIRES_AT);
        when(row.getString("state")).thenAnswer(ignored -> state.get());
        when(row.getObject("order_id", Long.class)).thenAnswer(ignored -> "CONSUMED".equals(state.get()) ? 211L : null);
        when(row.getBigDecimal("captured_amount")).thenAnswer(ignored -> "CONSUMED".equals(state.get()) ? amount("80") : null);
        when(row.getBoolean("merchandise_only")).thenAnswer(ignored -> "CONSUMED".equals(state.get()));
        if (coupon != null) {
            when(row.getBytes("coupon_reference")).thenReturn(coupon.getBytes(StandardCharsets.UTF_8));
        }
        when(db.query(contains("SELECT customer_id, checkout_cart"), anyMapper(), eq(APP), eq(SHOP),
                eq(GENERATION), eq(REQUEST.toString()))).thenAnswer(call -> {
                    time.set(afterWait);
                    RowMapper<?> mapper = call.getArgument(1);
                    return List.of(mapper.mapRow(row, 0));
                });
    }

    private void activeInstallation() {
        when(db.query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP)))
                .thenReturn(List.of(true));
    }

    private void available(BigDecimal balance) {
        var installation = new Installation(APP, SHOP, GENERATION);
        var settings = new CashbackRules.Settings(BRL, amount("10"), amount("50"), 0, 10, amount("20"));
        when(rules.effectiveAt(installation, NOW)).thenReturn(Optional.of(new CashbackRules.Version(
                installation, 1, NOW, CashbackRules.Policy.NET_MERCHANDISE_NO_CASHBACK, settings)));
        when(db.query(contains(BALANCE), anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(BUYER), eq("BRL"), eq(TIME)))
                .thenReturn(List.of(new Credit(82, balance, EXPIRES)));
    }

    private static <T> RowMapper<T> anyMapper() {
        return ArgumentMatchers.any();
    }

    private static BigDecimal amount(String value) {
        return new BigDecimal(value).setScale(2);
    }
}
