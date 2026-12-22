package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackRefundEvidenceTest.paid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CashbackRefundsTest {
    private static final String APP = "721";
    private static final Claim JOB = new Claim(7, 991, 2, 81, 1, 1, "lease");
    private static final Instant PAID = Instant.parse("2026-12-22T11:40:00Z");
    private static final Instant VERSION = PAID.plusSeconds(120);
    private static final LocalDateTime NOW = LocalDateTime.ofInstant(VERSION, ZoneOffset.UTC);
    private static final Snapshot PARTIAL = new Snapshot(VERSION, "open", "partially_refunded", PAID);
    private static final Snapshot FULL = new Snapshot(VERSION, "cancelled", "refunded", PAID);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackRefunds refunds = new CashbackRefunds(db, APP);

    @BeforeEach
    void writing() {
        when(db.update(anyString(), any(Object[].class))).thenReturn(1);
    }

    @Test
    void cancelsAnUnpaidReservationWithoutMakingACreditOrInferringARefund() {
        var cancelled = new Snapshot(VERSION, "cancelled", "pending", null);

        assertThat(refunds.reconcile(JOB, cancelled, new CashbackRefundEvidence("BRL", List.of()), NOW)).isEmpty();

        verify(db).update(contains("AND r.order_id = ?"), eq(NOW), eq(81L), eq(APP), eq(991L), eq(2L), eq(81L));
        verify(db, never()).update(contains("a.credit_order_id = ?"), any(Object[].class));
        verify(db, never()).update(contains("UPDATE cashback_credits"), any(Object[].class));
        verify(db, never()).update(contains("INSERT INTO cashback_refund_adjustments"), any(Object[].class));
    }

    @Test
    void reversesTwoAndThreeAcrossTheOriginalPartialsAndDoesNotRepeatTheFullRefund() throws Exception {
        var first = new CashbackRefundEvidence("BRL", List.of(paid("10000", 0), paid("-4000", 30)));
        var second = new CashbackRefundEvidence("BRL", List.of(paid("-6000", 60), paid("10000", 0), paid("-4000", 30)));
        credit(81, creditRow("PENDING", "100.00", "100.00", "5.00", "5.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "0", "0", "0", "0");
        consumed(81, "0.00");

        assertThat(refunds.reconcile(JOB, PARTIAL, first, NOW)).isEmpty();
        verify(db).update(contains("UPDATE cashback_credits"), eq("PENDING"), eq(amount("3.00")),
                eq(APP), eq(991L), eq(2L), eq(81L));
        adjustment(81, "REVERSAL", "40.00", "2.00", "-2.00", "0.00");

        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "3.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "40.00", "2.00", "-2.00", "0.00");
        reserved(81, "1.00");

        assertThat(refunds.reconcile(JOB, FULL, second, NOW)).isEmpty();
        verify(db).update(contains("UPDATE cashback_credits"), eq("REVOKED"), eq(amount("0.00")),
                eq(APP), eq(991L), eq(2L), eq(81L));
        verify(db).update(contains("a.credit_order_id = ?"), eq(NOW), eq(81L), eq(APP), eq(991L), eq(2L), eq(81L));
        adjustment(81, "REVERSAL", "100.00", "3.00", "-3.00", "0.00");

        progress(81, "REVERSAL", "100.00", "5.00", "-5.00", "0.00");
        assertThat(refunds.reconcile(JOB, FULL, second, NOW)).isEmpty();
        assertThat(refunds.reconcile(JOB, PARTIAL, first, NOW)).contains(Review.REFUND_EVIDENCE_INCOMPLETE);
        verify(db, times(2)).update(contains("INSERT INTO cashback_credit_movements"), any(Object[].class));
    }

    @Test
    void aPartialRefundWithAmbiguousAttributionLeavesTheCreditAndReservationsIntact() throws Exception {
        var evidence = new CashbackRefundEvidence("BRL", List.of(paid("11500", 0), paid("-4000", 30)));
        credit(81, creditRow("AVAILABLE", "100.00", "115.00", "5.00", "5.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "0", "0", "0", "0");

        assertThat(refunds.reconcile(JOB, PARTIAL, evidence, NOW)).contains(Review.REFUND_ALLOCATION_UNCERTAIN);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void aPaidCancellationWithoutHistoryLeavesTheCreditAndReservationsIntact() throws Exception {
        var cancelled = new Snapshot(VERSION, "cancelled", "paid", PAID);
        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "5.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "0", "0", "0", "0");

        assertThat(refunds.reconcile(JOB, cancelled, new CashbackRefundEvidence("BRL", List.of()), NOW))
                .contains(Review.REFUND_EVIDENCE_INCOMPLETE);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void aRepeatedPartialRefundPreservesNewReservationsAgainstTheRemainingCredit() throws Exception {
        var evidence = new CashbackRefundEvidence("BRL", List.of(paid("100", 0), paid("-40", 30)));
        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "5.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "0", "0", "0", "0");
        consumed(81, "0");
        reserved(81, "4.00");

        assertThat(refunds.reconcile(JOB, PARTIAL, evidence, NOW)).isEmpty();
        verify(db).update(contains("a.credit_order_id = ?"), eq(NOW), eq(81L), eq(APP), eq(991L), eq(2L), eq(81L));

        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "3.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "40.00", "2.00", "-2.00", "0.00");
        reserved(81, "3.00");

        var later = NOW.plusMinutes(1);
        assertThat(refunds.reconcile(JOB, PARTIAL, evidence, later)).isEmpty();
        verify(db, times(1)).update(contains("SET r.state = 'INVALIDATED'"), any(Object[].class));
        verify(db, times(1)).update(contains("INSERT INTO cashback_refund_adjustments"), any(Object[].class));
    }

    @Test
    void aNewConfirmedRefundKeepsReservationsThatStillFitWithinTheRemainingCredit() throws Exception {
        var evidence = new CashbackRefundEvidence("BRL", List.of(paid("100", 0), paid("-40", 30)));
        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "5.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "0", "0", "0", "0");
        consumed(81, "0");
        reserved(81, "3.00");

        assertThat(refunds.reconcile(JOB, PARTIAL, evidence, NOW)).isEmpty();
        adjustment(81, "REVERSAL", "40.00", "2.00", "-2.00", "0.00");
        verify(db, never()).update(contains("SET r.state = 'INVALIDATED'"), any(Object[].class));
    }

    @Test
    void recordsTheConsumedPartWithoutReducingOtherBalancesOrInventingDebt() throws Exception {
        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "1.00", NOW.plusDays(30)));
        progress(81, "REVERSAL", "0", "0.00", "0.00", "0.00");
        consumed(81, "4.00");
        reserved(81, "0.00");
        var evidence = new CashbackRefundEvidence("BRL", List.of(paid("100", 0), paid("-40", 30)));

        assertThat(refunds.reconcile(JOB, PARTIAL, evidence, NOW)).contains(Review.REFUND_CONSUMED_REVIEW);
        verify(db).update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(amount("0.00")),
                eq(APP), eq(991L), eq(2L), eq(81L));
        adjustment(81, "REVERSAL", "40.00", "2.00", "-1.00", "1.00");
        verify(db, never()).update(contains("INSERT INTO cashback_debt_movements"), any(Object[].class));
        verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L),
                eq(81L), eq("REVERSAL"), eq("81:81:40.00"), eq("BRL"), eq(amount("-1.00")), eq(NOW));
    }

    @Test
    void appliesDebtOnlyToNewPartialsWhileRetainingAllPriorHistory() throws Exception {
        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "0.00", NOW.plusDays(30)));
        consumed(81, "5.00");
        progress(81, "REVERSAL", "0", "0.00", "0.00", "0.00");
        var cutoff = LocalDateTime.ofInstant(PAID.plusSeconds(40), ZoneOffset.UTC);
        var switchBack = LocalDateTime.ofInstant(PAID.plusSeconds(65), ZoneOffset.UTC);
        when(db.query(contains("FROM cashback_refund_policies"),
                org.mockito.ArgumentMatchers.<RowMapper<CashbackRefundPolicy.Version>>any(), eq(APP), eq(991L))).thenReturn(List.of(
                new CashbackRefundPolicy.Version(cutoff, CashbackRefundPolicy.Mode.DEBT),
                new CashbackRefundPolicy.Version(switchBack, CashbackRefundPolicy.Mode.ABSORB)));
        var evidence = new CashbackRefundEvidence("BRL",
                List.of(paid("100", 0), paid("-40", 30), paid("-20", 60), paid("-40", 90)));

        assertThat(refunds.reconcile(JOB, FULL, evidence, NOW)).contains(Review.REFUND_CONSUMED_REVIEW);
        adjustment(81, "REVERSAL", "100.00", "5.00", "0.00", "5.00");
        verify(db).update(contains("INSERT INTO cashback_debt_movements"),
                eq(APP), eq(991L), eq(2L), eq(321L), eq("BRL"), eq("REVERSAL"), eq(81L),
                equalAmount("100.00"), equalAmount("1.00"), eq(NOW));

        progress(81, "REVERSAL", "100.00", "5.00", "0.00", "5.00");
        assertThat(refunds.reconcile(JOB, FULL, evidence, NOW)).contains(Review.REFUND_CONSUMED_REVIEW);
        verify(db, times(1)).update(contains("INSERT INTO cashback_debt_movements"), any(Object[].class));
    }

    @Test
    void anOverdueCreditExpiresBeforeReversalWithoutCountingExpiredBalanceAsConsumed() throws Exception {
        credit(81, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "5.00", NOW));
        progress(81, "REVERSAL", "0", "0", "0", "0");
        consumed(81, "0");
        reserved(81, "1.00");
        var evidence = new CashbackRefundEvidence("BRL", List.of(paid("100", 0), paid("-100", 30)));

        assertThat(refunds.reconcile(JOB, FULL, evidence, NOW)).isEmpty();
        verify(db).update(contains("UPDATE cashback_credits"), eq("EXPIRED"), eq(BigDecimal.ZERO),
                eq(APP), eq(991L), eq(2L), eq(81L));
        verify(db).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L),
                eq(81L), eq("EXPIRATION"), eq("81"), eq("BRL"), eq(amount("-5.00")), eq(NOW));
        adjustment(81, "REVERSAL", "100.00", "5.00", "0", "0");
        verify(db, never()).update(contains("INSERT INTO cashback_credit_movements"), eq(APP), eq(991L), eq(81L),
                eq("REVERSAL"), anyString(), eq("BRL"), any(BigDecimal.class), eq(NOW));
    }

    @Test
    void confirmedRefundStagesEvidenceButOnlyAnOperatorRestoresUnexpiredCredit() throws Exception {
        redemption(false, allocation(42, "3.00", "0.00"), allocation(44, "2.00", "0.00"));
        credit(42, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "2.00", NOW.plusDays(1)));
        credit(44, creditRow("AVAILABLE", "40.00", "40.00", "2.00", "0.00", NOW));
        progress(81, "RESTORATION", "0", "0", "0", "0");
        var evidence = new CashbackRefundEvidence("BRL", List.of(paid("8000", 0), paid("-8000", 30)));

        assertThat(refunds.reconcile(JOB, FULL, evidence, NOW)).contains(Review.REFUND_REDEMPTION_REVIEW);
        verify(db, never()).update(contains("UPDATE cashback_credits"), any(Object[].class));
        adjustment(42, "RESTORATION", "80.00", "3.00", "0.00", "0");
        adjustment(44, "RESTORATION", "80.00", "2.00", "0.00", "0");

        progress(81, "RESTORATION", "80.00", "5.00", "0", "0");
        assertThat(refunds.reconcile(JOB, FULL, evidence, NOW)).contains(Review.REFUND_REDEMPTION_REVIEW);
        verify(db, times(2)).update(contains("UPDATE cashback_redemption_allocations"), any(Object[].class));
        redemption(false, allocation(42, "3.00", "3.00"), allocation(44, "2.00", "2.00"));
        progress(42, "REVERSAL", "0", "0", "0", "0");
        consumed(42, "0.00");
        manualTotals(42, "0.00", "0.00");
        var ana = new MerchantOperator(new Installation(APP, 991, 2), "cashback:ana");
        var request = UUID.randomUUID();

        assertThat(refunds.approve(ana, 81, request, "Reembolso conferido", amount("5.00"), NOW)).isFalse();
        verify(db, never()).update(contains("UPDATE cashback_credits"), any(Object[].class));
        assertThat(refunds.approve(ana, 81, request, "Reembolso conferido", amount("3.00"), NOW)).isTrue();

        verify(db).update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(amount("5.00")),
                eq(APP), eq(991L), eq(2L), eq(42L));
        verify(db).update(contains("INSERT INTO cashback_manual_restorations"),
                eq(APP), eq(991L), eq(2L), eq(request.toString()), eq(81L), eq("cashback:ana"),
                eq("Reembolso conferido"), eq("BRL"), eq(amount("3.00")), eq(amount("80.00")), eq(NOW));
        when(db.query(contains("FROM cashback_manual_restorations"), org.mockito.ArgumentMatchers.<RowMapper<Boolean>>any(),
                eq(APP), eq(991L), eq(2L), eq(request.toString()))).thenReturn(List.of(true));
        assertThat(refunds.approve(ana, 81, request, "Reembolso conferido", amount("3.00"), NOW)).isTrue();
        verify(db, times(1)).update(contains("UPDATE cashback_credits"), any(Object[].class));
    }

    @Test
    void aManualPartialRestorationRespectsReversalsAndPreviouslyApprovedAmounts() throws Exception {
        redemption(true, allocation(42, "4.00", "2.00"));
        credit(42, creditRow("AVAILABLE", "100.00", "100.00", "5.00", "0.00", NOW.plusDays(1)));
        progress(81, "RESTORATION", "40.00", "2.00", "0", "0");
        progress(42, "REVERSAL", "40.00", "2.00", "-1.00", "1.00");
        consumed(42, "2.00");
        manualTotals(42, "1.00", "0.00");
        var luis = new MerchantOperator(new Installation(APP, 991, 2), "cashback:luis");
        var request = UUID.randomUUID();

        assertThat(refunds.approve(luis, 81, request, "Parcial", amount("1.01"), NOW)).isFalse();
        assertThat(refunds.approve(luis, 81, request, "Parcial", amount("1.00"), NOW)).isTrue();
        verify(db).update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(amount("1.00")),
                eq(APP), eq(991L), eq(2L), eq(42L));
        verify(db).update(contains("INSERT INTO cashback_manual_restorations"),
                eq(APP), eq(991L), eq(2L), eq(request.toString()), eq(81L), eq("cashback:luis"),
                eq("Parcial"), eq("BRL"), eq(amount("1.00")), eq(amount("40.00")), eq(NOW));
    }

    private void manualTotals(long credit, String manual, String legacy) {
        when(db.queryForObject(contains("SUM(amount), 0) FROM cashback_manual_restoration_items"),
                eq(BigDecimal.class), eq(APP), eq(991L), eq(2L), eq(81L), eq(credit))).thenReturn(amount(manual));
        when(db.queryForObject(contains("SUM(balance_delta), 0) FROM cashback_refund_adjustments"),
                eq(BigDecimal.class), eq(APP), eq(991L), eq(2L), eq(81L), eq(credit))).thenReturn(amount(legacy));
    }

    @Test
    void refundRestorationDoesNotUndoAManualBalanceReduction() throws Exception {
        redemption(true, allocation(42, "4.00", "2.00"));
        var row = creditRow("AVAILABLE", "100.00", "100.00", "5.00", "0.00", NOW.plusDays(1));
        when(row.getBigDecimal("manual_delta")).thenReturn(amount("-0.50"));
        credit(42, row);
        progress(81, "RESTORATION", "40.00", "2.00", "0", "0");
        progress(42, "REVERSAL", "40.00", "2.00", "-1.00", "1.00");
        consumed(42, "2.00");
        manualTotals(42, "0.00", "0.00");
        var operator = new MerchantOperator(new Installation(APP, 991, 2), "cashback:ana");
        var request = UUID.randomUUID();

        assertThat(refunds.approve(operator, 81, request, "Parcial", amount("0.51"), NOW)).isFalse();
        assertThat(refunds.approve(operator, 81, request, "Parcial", amount("0.50"), NOW)).isTrue();
        verify(db).update(contains("UPDATE cashback_credits"), eq("AVAILABLE"), eq(amount("0.50")),
                eq(APP), eq(991L), eq(2L), eq(42L));
    }

    @Test
    void calculatesCumulativeCentReversalsWithNoLiabilityAboveTheGrant() {
        var currency = Currency.getInstance("BRL");
        var granted = amount("0.05");
        var paid = amount("1.01");
        var targets = List.of("0.33", "0.66", "0.99", "1.01").stream()
                .map(refund -> CashbackRefunds.proportional(granted, amount(refund), paid, currency)).toList();

        assertThat(targets).containsExactly(amount("0.01"), amount("0.03"), amount("0.04"), granted);
    }

    private void credit(long order, ResultSet row) {
        when(db.query(contains("FROM cashback_credits"), mapper(), eq(APP), eq(991L), eq(2L), eq(order)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
    }

    private void redemption(boolean merchandiseOnly, ResultSet... allocations) throws SQLException {
        var sale = mock(ResultSet.class);
        when(sale.getString("reservation_id")).thenReturn("reservation");
        when(sale.getLong("customer_id")).thenReturn(321L);
        when(sale.getString("currency")).thenReturn("BRL");
        when(sale.getBigDecimal("captured_amount")).thenReturn(amount("80.00"));
        when(sale.getBoolean("merchandise_only")).thenReturn(merchandiseOnly);
        when(db.query(contains("state = 'CONSUMED'"), mapper(), eq(APP), eq(991L), eq(2L), eq(81L)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(sale, 0)));
        when(db.query(contains("ORDER BY credit_order_id FOR UPDATE"), mapper(), eq(APP), eq(991L), eq(2L),
                eq("reservation"))).thenAnswer(call -> {
                    var read = call.<RowMapper<?>>getArgument(1);
                    var records = new java.util.ArrayList<>();
                    for (ResultSet allocation : allocations) {
                        records.add(read.mapRow(allocation, 0));
                    }
                    return records;
                });
    }

    private void consumed(long order, String value) {
        when(db.queryForObject(contains("SUM(a.amount - a.refund_accounted)"), eq(BigDecimal.class), eq(APP),
                eq(991L), eq(2L), eq(order))).thenReturn(amount(value));
    }

    private void reserved(long order, String value) {
        when(db.queryForObject(contains("SUM(a.amount)"), eq(BigDecimal.class), eq(APP),
                eq(991L), eq(2L), eq(order))).thenReturn(amount(value));
    }

    private void progress(long order, String kind, String cash, String request, String balance, String consumed)
            throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getBigDecimal(1)).thenReturn(amount(cash));
        when(row.getBigDecimal(2)).thenReturn(amount(request));
        when(row.getBigDecimal(3)).thenReturn(amount(balance));
        when(row.getBigDecimal(4)).thenReturn(amount(consumed));
        when(db.queryForObject(contains("MAX(refunded_cash)"), mapper(), eq(APP), eq(991L), eq(2L), eq(order), eq(kind)))
                .thenAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(row, 0));
    }

    private void adjustment(long credit, String kind, String cash, String requested, String delta, String consumed) {
        verify(db).update(contains("INSERT INTO cashback_refund_adjustments"), eq(APP), eq(991L), eq(2L),
                eq(81L), eq(credit), eq(kind), equalAmount(cash), equalAmount(requested), equalAmount(delta),
                equalAmount(consumed), eq(NOW));
    }

    private static BigDecimal equalAmount(String value) {
        return argThat(actual -> actual != null && actual.compareTo(amount(value)) == 0);
    }

    private static ResultSet creditRow(String state, String base, String captured, String granted, String remaining,
            LocalDateTime expiry) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("customer_id")).thenReturn(321L);
        when(row.getString("currency")).thenReturn("BRL");
        when(row.getBigDecimal("eligible_base")).thenReturn(amount(base));
        when(row.getBigDecimal("captured_amount")).thenReturn(amount(captured));
        when(row.getBigDecimal("manual_delta")).thenReturn(BigDecimal.ZERO);
        when(row.getBigDecimal("granted_amount")).thenReturn(amount(granted));
        when(row.getBigDecimal("remaining_amount")).thenReturn(amount(remaining));
        when(row.getString("state")).thenReturn(state);
        when(row.getObject("expires_at", LocalDateTime.class)).thenReturn(expiry);
        return row;
    }

    private static ResultSet allocation(long order, String amount, String accounted) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("credit_order_id")).thenReturn(order);
        when(row.getBigDecimal("amount")).thenReturn(amount(amount));
        when(row.getBigDecimal("refund_accounted")).thenReturn(amount(accounted));
        return row;
    }

    private static BigDecimal amount(String value) {
        return new BigDecimal(value);
    }

    private static RowMapper<?> mapper() {
        return any();
    }
}
