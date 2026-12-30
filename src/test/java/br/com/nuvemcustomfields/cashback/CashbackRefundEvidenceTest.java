package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackRefundEvidence.Entry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

class CashbackRefundEvidenceTest {
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Instant PAID = Instant.parse("2026-12-22T11:40:00Z");
    private static final Instant REVISION = PAID.plusSeconds(120);
    private static final Snapshot PARTIAL = new Snapshot(REVISION, "open", "partially_refunded", PAID);

    @Test
    void calibratesTheHistoryAndAddsOnlyConfirmedNegativeChangesInAnyOrder() {
        var evidence = new CashbackRefundEvidence("BRL", List.of(
                paid("-1200", 30), new Entry("CANCELLED", "0", null), paid("10000", 0), paid("-2800", 15)));

        assertThat(evidence.refunded(BRL, new BigDecimal("100.00"), PARTIAL))
                .contains(new BigDecimal("40.00"));
        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("100", 0), paid("-40.00", 30)))
                .refunded(BRL, new BigDecimal("100.00"), PARTIAL)).contains(new BigDecimal("40.00"));
    }

    @Test
    void partitionsCumulativeRefundsAtTheFinancialPolicyChange() {
        var evidence = new CashbackRefundEvidence("BRL", List.of(
                paid("10000", 0), paid("-2800", 15), paid("-1200", 30)));
        var captured = new BigDecimal("100.00");

        assertThat(evidence.refundedBefore(BRL, captured, PARTIAL, PAID.plusSeconds(30)))
                .contains(new BigDecimal("28.00"));
        assertThat(evidence.refunded(BRL, captured, PARTIAL)).contains(new BigDecimal("40.00"));
    }

    @Test
    void refusesUnanchoredHistoryDuplicateRefundsAndChronologyOutsideTheReadRevision() {
        var refund = paid("-4000", 30);
        var captured = new BigDecimal("100.00");
        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("10000", 0), refund, refund))
                .refunded(BRL, captured, PARTIAL)).isEmpty();
        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("10000", 0), paid("-4000", 121)))
                .refunded(BRL, captured, PARTIAL)).isEmpty();
        assertThat(new CashbackRefundEvidence("ARS", List.of(paid("10000", 0), refund))
                .refunded(BRL, captured, PARTIAL)).isEmpty();
        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("9999", 0), refund))
                .refunded(BRL, captured, PARTIAL)).isEmpty();
        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("10000", 0), refund))
                .refunded(BRL, null, PARTIAL)).isEmpty();
    }

    @Test
    void requiresProofOfTheWholeCaptureWhenTheOrderReportsAFullRefund() {
        var full = new Snapshot(REVISION, "cancelled", "refunded", PAID);
        var captured = new BigDecimal("100.00");

        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("10000", 0), paid("-4000", 30)))
                .refunded(BRL, captured, full)).isEmpty();
        assertThat(new CashbackRefundEvidence("BRL", List.of(paid("10000", 0), paid("-4000", 30), paid("-6000", 50)))
                .refunded(BRL, captured, full)).contains(captured);
    }

    static Entry paid(String amount, long seconds) {
        return new Entry("PAID", amount, PAID.plusSeconds(seconds));
    }
}
