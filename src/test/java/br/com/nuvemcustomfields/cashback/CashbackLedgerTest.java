package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Grant;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Redemption;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Merchandise;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import br.com.nuvemcustomfields.cashback.CashbackRules.Policy;
import br.com.nuvemcustomfields.cashback.CashbackRules.Settings;
import br.com.nuvemcustomfields.cashback.CashbackRules.Version;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;

class CashbackLedgerTest {
    private static final String APP = "721";
    private static final Claim JOB = new Claim(7, 991, 2, 81, 3, 1, "lease");
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Snapshot PAID = new Snapshot(NOW.minusSeconds(30), "open", "paid", NOW.minusSeconds(60));
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Amounts AMOUNTS = new Amounts(BRL, decimal("100"), decimal("10"), decimal("15"),
            decimal("5"), Redemption.NONE_CONFIRMED);
    private static final Merchandise BUYER = new Merchandise(321, AMOUNTS);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackRules rules = mock(CashbackRules.class);
    private final CashbackEntitlements entitlements = mock(CashbackEntitlements.class);
    private final CashbackLedger ledger = new CashbackLedger(db, rules, APP, entitlements);

    @Test
    void insertsOnePendingCreditAndAuditableMovementWithAppliedRuleAndFullRemainingAmount() {
        ruleGrants(JOB, PAID);

        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();

        var writes = inOrder(db);
        writes.verify(db).query(contains("FROM cashback_credits"), anyMapper(), eq(APP), eq(991L), eq(81L));
        writes.verify(db).update(contains("'PENDING'"), eq(APP), eq(991L), eq(81L), eq(2L), eq(321L), eq(4L),
                eq("BRL"), eq(decimal("90.00")), eq(decimal("4.50")), eq(decimal("4.50")),
                eq(utc(PAID.paidAt())), eq(utc(PAID.version())), eq(utc(NOW)),
                eq(utc(PAID.paidAt()).plusDays(7)), eq(utc(PAID.paidAt()).plusDays(37)), eq(decimal("110.00")), org.mockito.ArgumentMatchers.isNull());
        writes.verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("GRANT"), eq("81"), eq("BRL"),
                eq(decimal("4.50")), eq(utc(NOW)));
    }

    @Test
    void freezesTheDeadlinesInUtcEvenAcrossAnOffsetChangeAndALateWebhook() {
        var paidAt = OffsetDateTime.parse("2026-03-08T01:59:59.123456-05:00").toInstant();
        var payment = new Snapshot(NOW.minusSeconds(30), "open", "paid", paidAt);
        ruleGrants(JOB, payment);

        assertThat(ledger.grant(JOB, payment, BUYER, NOW)).isEmpty();

        verify(db).update(contains("'PENDING'"), eq(APP), eq(991L), eq(81L), eq(2L), eq(321L), eq(4L),
                eq("BRL"), eq(decimal("90.00")), eq(decimal("4.50")), eq(decimal("4.50")),
                eq(LocalDateTime.parse("2026-03-08T06:59:59.123456")), eq(utc(payment.version())), eq(utc(NOW)),
                eq(LocalDateTime.parse("2026-03-15T06:59:59.123456")),
                eq(LocalDateTime.parse("2026-04-14T06:59:59.123456")), eq(decimal("110.00")), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void repeatsTheSameOrderAcrossSignalsPaidTransitionsAndReinstallWithoutRecreatingIt() {
        existingCredit(991);
        var newer = new Snapshot(NOW, "closed", "paid", NOW.minusSeconds(10));
        var reinstalled = new Claim(8, 991, 3, 81, 1, 1, "different");
        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();
        assertThat(ledger.grant(JOB, newer, BUYER, NOW)).isEmpty();
        assertThat(ledger.grant(reinstalled, newer, Review.CREDIT_DISCOUNT_UNATTRIBUTED, NOW)).isEmpty();

        verifyNoInteractions(rules);
        verify(db, never()).update(contains("INSERT"), any(Object[].class));
    }

    @Test
    void anOrderNumberFromAnotherStoreDoesNotPreventTheNewCredit() {
        existingCredit(991);
        var other = new Claim(8, 992, 2, 81, 1, 1, "other-store");
        ruleGrants(other, PAID);
        assertThat(ledger.grant(other, PAID, BUYER, NOW)).isEmpty();
        verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(992L), eq(81L),
                eq("GRANT"), eq("81"), eq("BRL"),
                eq(decimal("4.50")), eq(utc(NOW)));
    }

    @Test
    void unpaidOrReversedOrdersNeverReadOrChangeTheLedger() {
        assertThat(ledger.grant(JOB, new Snapshot(NOW, "open", "pending", null), BUYER, NOW)).isEmpty();
        assertThat(ledger.grant(JOB, new Snapshot(NOW, "cancelled", "paid", PAID.paidAt()), BUYER, NOW)).isEmpty();
        assertThat(ledger.grant(JOB, new Snapshot(NOW, "open", "refunded", PAID.paidAt()), BUYER, NOW)).isEmpty();
        verifyNoInteractions(db, rules);
    }

    @Test
    void parksAmbiguityAndKeepsIneligibleOrdersWithoutMovements() {
        entitled(JOB.store(), PAID.paidAt(), null);
        var installation = new Installation(APP, JOB.store(), JOB.generation());
        assertThat(ledger.grant(JOB, PAID, Review.CREDIT_DISCOUNT_UNATTRIBUTED, NOW)).isEmpty();
        when(rules.effectiveAt(installation, PAID.paidAt())).thenReturn(Optional.of(version(installation, PAID)));
        assertThat(ledger.grant(JOB, PAID, Review.CREDIT_DISCOUNT_UNATTRIBUTED, NOW))
                .contains(Review.CREDIT_DISCOUNT_UNATTRIBUTED);
        when(rules.evaluateGrant(installation, PAID, BUYER.amounts()))
                .thenReturn(new Grant(BRL, decimal("90.00"), decimal("0.00"), Outcome.CURRENCY_MISMATCH, null),
                        new Grant(BRL, decimal("90.00"), decimal("0.00"), Outcome.NO_RULE, null),
                        new Grant(BRL, decimal("90.00"), decimal("0.00"), Outcome.CASHBACK_USED, null));

        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).contains(Review.CREDIT_CURRENCY_MISMATCH);
        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();
        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();
        verify(db, never()).update(contains("INSERT"), any(Object[].class));
    }

    @Test
    void propagatesFailedMovementAndRequiresTheQueueTransaction() throws Exception {
        ruleGrants(JOB, PAID);
        when(db.update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("GRANT"), eq("81"), eq("BRL"),
                eq(decimal("4.50")), eq(utc(NOW)))).thenThrow(new DataAccessResourceFailureException("mock"));

        assertThatThrownBy(() -> ledger.grant(JOB, PAID, BUYER, NOW))
                .isInstanceOf(DataAccessResourceFailureException.class);
        var mutation = CashbackLedger.class.getMethod("grant", Claim.class, Snapshot.class,
                CashbackPaidOrder.Evidence.class, Instant.class);
        assertThat(mutation.getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @Test
    void leavesFutureCreditsPendingAndRecordsJustOneReleaseAtTheBoundary() throws Exception {
        Instant before = NOW.minusNanos(1000);
        when(db.query(contains("FOR UPDATE SKIP LOCKED"), anyMapper(), eq(APP), eq(utc(before))))
                .thenReturn(List.of());
        var row = dueRow("PENDING", NOW.plusSeconds(60), "4.50");
        when(db.query(contains("FOR UPDATE SKIP LOCKED"), anyMapper(), eq(APP), eq(utc(NOW))))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .thenReturn(List.of());
        when(db.update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(decimal("4.50")),
                eq(APP), eq(991L), eq(81L), eq(2L), eq("PENDING"))).thenReturn(1);

        assertThat(ledger.advanceNext(before)).isFalse();
        assertThat(ledger.advanceNext(NOW)).isTrue();
        assertThat(ledger.advanceNext(NOW)).isFalse();

        verify(db).query(argThat(sql -> sql.contains("c.lifecycle_due_at <= ?")
                && sql.contains("i.client_id = c.client_id") && sql.contains("i.store_id = c.store_id")
                && sql.contains("i.generation = c.generation") && sql.contains("i.revoked_at IS NULL")
                && sql.contains("FOR UPDATE SKIP LOCKED")), anyMapper(), eq(APP), eq(utc(before)));
        var writes = inOrder(db);
        writes.verify(db).update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(decimal("4.50")),
                eq(APP), eq(991L), eq(81L), eq(2L), eq("PENDING"));
        writes.verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("RELEASE"), eq("81"), eq("BRL"), eq(BigDecimal.ZERO), eq(utc(NOW)));
    }

    @Test
    void offsetsDebtFromAnEarlierInstallationOnlyWhenNewCreditReleases() throws Exception {
        var row = dueRow("PENDING", NOW.plusSeconds(60), "4.50");
        when(row.getLong("customer_id")).thenReturn(321L);
        when(row.getLong("generation")).thenReturn(3L);
        dueAtNow(row);
        when(db.queryForObject(contains("SUM(amount)"), eq(BigDecimal.class),
                eq(APP), eq(991L), eq(321L), eq("BRL"))).thenReturn(decimal("2.00"));
        when(db.update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(decimal("2.50")),
                eq(APP), eq(991L), eq(81L), eq(3L), eq("PENDING"))).thenReturn(1);
        when(db.update(contains("INSERT INTO cashback_debt_movements"), eq(APP), eq(991L), eq(3L),
                eq(321L), eq("BRL"), eq("OFFSET"), eq(81L), eq(BigDecimal.ZERO), eq(decimal("-2.00")),
                eq(utc(NOW)))).thenReturn(1);

        assertThat(ledger.advanceNext(NOW)).isTrue();
        verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("ADJUSTMENT"), eq("81"), eq("BRL"), eq(decimal("-2.00")), eq(utc(NOW)));
    }

    @Test
    void gatesNewRedemptionsAcrossInstallationsAndKeepsBuyersAndStoresIsolated() {
        when(db.query(contains("GROUP BY currency HAVING SUM(amount) > 0"), org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
                eq(APP), eq(991L), eq(321L))).thenReturn(List.of("BRL"), List.of());
        assertThat(ledger.redemptionBlockedByDebt(991L, 321L)).isTrue();
        assertThat(ledger.redemptionBlockedByDebt(992L, 321L)).isFalse();
        assertThat(ledger.redemptionBlockedByDebt(991L, 322L)).isFalse();
        assertThat(ledger.redemptionBlockedByDebt(991L, 321L)).isFalse();
    }

    @Test
    void expiresOnlyTheRemainingAmountAtTheExclusiveDeadline() throws Exception {
        dueAtNow(dueRow("AVAILABLE", NOW, "1.28"));
        expectExpiration("AVAILABLE");

        assertThat(ledger.advanceNext(NOW)).isTrue();

        verifyExpiration("AVAILABLE", "1.28");
    }

    @Test
    void expiresAnOverduePendingCreditWithoutALateRelease() throws Exception {
        dueAtNow(dueRow("PENDING", NOW.minusSeconds(1), "4.50"));
        expectExpiration("PENDING");

        assertThat(ledger.advanceNext(NOW)).isTrue();

        verifyExpiration("PENDING", "4.50");
        verify(db, never()).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("RELEASE"), eq("81"), eq("BRL"), eq(BigDecimal.ZERO), eq(utc(NOW)));
    }

    @Test
    void rollsBackWhenTheAuditWriteFailsAndRetriesTheSameCredit() throws Exception {
        dueAtNow(dueRow("AVAILABLE", NOW, "1.28"));
        expectExpiration("AVAILABLE");
        when(db.update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("EXPIRATION"), eq("81"), eq("BRL"), eq(decimal("-1.28")), eq(utc(NOW))))
                .thenThrow(new DataAccessResourceFailureException("mock")).thenReturn(1);
        var manager = mock(PlatformTransactionManager.class);
        var failed = new SimpleTransactionStatus();
        var recovered = new SimpleTransactionStatus();
        when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(failed, recovered);
        var proxy = new ProxyFactory(ledger);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        var transactional = (CashbackLedger) proxy.getProxy();

        assertThatThrownBy(() -> transactional.advanceNext(NOW)).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(transactional.advanceNext(NOW)).isTrue();

        var transactions = inOrder(manager);
        transactions.verify(manager).rollback(failed);
        transactions.verify(manager).commit(recovered);
    }

    private void dueAtNow(ResultSet row) {
        when(db.query(contains("FOR UPDATE SKIP LOCKED"), anyMapper(), eq(APP), eq(utc(NOW))))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
    }

    private static ResultSet dueRow(String state, Instant expiresAt, String remaining) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("store_id")).thenReturn(991L);
        when(row.getLong("order_id")).thenReturn(81L);
        when(row.getLong("generation")).thenReturn(2L);
        when(row.getString("state")).thenReturn(state);
        when(row.getString("currency")).thenReturn("BRL");
        when(row.getBigDecimal("remaining_amount")).thenReturn(decimal(remaining));
        when(row.getObject("expires_at", LocalDateTime.class)).thenReturn(utc(expiresAt));
        return row;
    }

    private void expectExpiration(String from) {
        when(db.update(contains("UPDATE cashback_credits"), eq("EXPIRED"), eq(BigDecimal.ZERO),
                eq(APP), eq(991L), eq(81L), eq(2L), eq(from))).thenReturn(1);
    }

    private void verifyExpiration(String from, String remaining) {
        var writes = inOrder(db);
        writes.verify(db).update(contains("UPDATE cashback_credits"), eq("EXPIRED"), eq(BigDecimal.ZERO),
                eq(APP), eq(991L), eq(81L), eq(2L), eq(from));
        writes.verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("EXPIRATION"), eq("81"), eq("BRL"), eq(decimal(remaining).negate()), eq(utc(NOW)));
    }

    private void ruleGrants(Claim job, Snapshot order) {
        entitled(job.store(), order.paidAt(), null);
        var installation = new Installation(APP, job.store(), job.generation());
        when(rules.evaluateGrant(installation, order, BUYER.amounts()))
                .thenReturn(new Grant(BRL, decimal("90.00"), decimal("4.50"), Outcome.ELIGIBLE,
                        version(installation, order)));
    }

    private static Version version(Installation installation, Snapshot order) {
        return new Version(installation, 4, order.paidAt().minusSeconds(300), Policy.NET_MERCHANDISE_NO_CASHBACK,
                new Settings(BRL, decimal("5"), decimal("10"), 7, 30, decimal("20")));
    }

    @Test
    void withoutActiveEntitlementNoCreditIsGrantedEvenWithRule() {
        when(entitlements.activeAt(APP, 991L, PAID.paidAt())).thenReturn(Optional.empty());
        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();
        assertThat(ledger.grant(JOB, PAID, Review.CREDIT_DISCOUNT_UNATTRIBUTED, NOW)).isEmpty();
        verifyNoInteractions(rules);
        verify(db, never()).update(contains("INSERT"), any(Object[].class));
    }

    @Test
    void creditLimitOfTheEntitlementCycleBlocksNewGrants() {
        entitled(991L, PAID.paidAt(), 2L);
        when(db.queryForObject(contains("COUNT(*) FROM cashback_credits"), eq(Long.class),
                eq(APP), eq(991L), any(), any())).thenReturn(2L);
        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();
        verifyNoInteractions(rules);
        verify(db, never()).update(contains("INSERT"), any(Object[].class));
    }

    private void entitled(long store, Instant paidAt, Long creditLimit) {
        var entitlement = new CashbackEntitlements.Entitlement(APP, store,
                CashbackEntitlements.State.ACTIVE, "PRO", creditLimit,
                creditLimit == null ? null : NOW.minusSeconds(86400),
                creditLimit == null ? null : NOW.plusSeconds(86400),
                false, NOW.minusSeconds(86400), NOW.plusSeconds(86400), null, null, "BILLING", 2L);
        when(entitlements.activeAt(APP, store, paidAt)).thenReturn(Optional.of(entitlement));
    }

    private void existingCredit(long store) {
        when(db.query(contains("FROM cashback_credits"), anyMapper(), eq(APP), eq(store), eq(81L)))
                .thenReturn(List.of(81L));
    }

    private static RowMapper<Long> anyMapper() {
        return any();
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
