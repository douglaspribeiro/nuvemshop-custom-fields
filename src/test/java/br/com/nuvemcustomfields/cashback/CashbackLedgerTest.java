package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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
    private final CashbackLedger ledger = new CashbackLedger(db, rules, APP);

    @Test
    void insertsOnePendingCreditAndAuditableMovementWithAppliedRuleAndFullRemainingAmount() {
        ruleGrants(JOB, PAID);

        assertThat(ledger.grant(JOB, PAID, BUYER, NOW)).isEmpty();

        var writes = inOrder(db);
        writes.verify(db).query(contains("FROM cashback_credits"), anyMapper(), eq(APP), eq(991L), eq(81L));
        writes.verify(db).update(contains("'PENDING'"), eq(APP), eq(991L), eq(81L), eq(2L), eq(321L), eq(4L),
                eq("BRL"), eq(decimal("90.00")), eq(decimal("4.50")), eq(decimal("4.50")),
                eq(utc(PAID.paidAt())), eq(utc(PAID.version())), eq(utc(NOW)));
        writes.verify(db).update(contains("'GRANT'"), eq(APP), eq(991L), eq(81L), eq("81"), eq("BRL"),
                eq(decimal("4.50")), eq(utc(NOW)));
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
        verify(db).update(contains("'GRANT'"), eq(APP), eq(992L), eq(81L), eq("81"), eq("BRL"),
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
        when(db.update(contains("'GRANT'"), eq(APP), eq(991L), eq(81L), eq("81"), eq("BRL"),
                eq(decimal("4.50")), eq(utc(NOW)))).thenThrow(new DataAccessResourceFailureException("mock"));

        assertThatThrownBy(() -> ledger.grant(JOB, PAID, BUYER, NOW))
                .isInstanceOf(DataAccessResourceFailureException.class);
        var mutation = CashbackLedger.class.getMethod("grant", Claim.class, Snapshot.class,
                CashbackPaidOrder.Evidence.class, Instant.class);
        assertThat(mutation.getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.MANDATORY);
    }

    private void ruleGrants(Claim job, Snapshot order) {
        var installation = new Installation(APP, job.store(), job.generation());
        when(rules.evaluateGrant(installation, order, BUYER.amounts()))
                .thenReturn(new Grant(BRL, decimal("90.00"), decimal("4.50"), Outcome.ELIGIBLE,
                        version(installation, order)));
    }

    private static Version version(Installation installation, Snapshot order) {
        return new Version(installation, 4, order.paidAt().minusSeconds(300), Policy.NET_MERCHANDISE_NO_CASHBACK,
                new Settings(BRL, decimal("5"), decimal("10"), 7, 30, decimal("20")));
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
