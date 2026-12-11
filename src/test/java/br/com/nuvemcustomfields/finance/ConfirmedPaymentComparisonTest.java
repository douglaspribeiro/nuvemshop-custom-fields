package br.com.nuvemcustomfields.finance;

import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static br.com.nuvemcustomfields.finance.FinancialEntry.Certainty.CONFIRMED;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Certainty.ESTIMATED;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Stage.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConfirmedPaymentComparisonTest {
    private final FinancialLedger ledger = mock(FinancialLedger.class);
    private final ConfirmedPaymentComparison service = new ConfirmedPaymentComparison(ledger);
    private final Instant now = Instant.parse("2024-03-31T19:00:00Z");

    @Test
    void clampsTheClosedIntervalToLeapFebruaryAndKeepsTodayPartial() {
        var report = service.compare(List.of(payment("previous", "2024-02-29", "BRL", "50"),
                payment("closed", "2024-03-29", "BRL", "80"), payment("extra", "2024-03-30", "BRL", "7"),
                payment("today", "2024-03-31", "BRL", "30"), payment("future", "2024-04-01", "BRL", "500")), "BRL", now);
        assertThat(report.cutoff()).isEqualTo(29);
        assertThat(report.previousObserved().gross()).isEqualByComparingTo("50");
        assertThat(report.currentObserved().gross()).isEqualByComparingTo("80");
        assertThat(report.currentObserved().average()).isEqualByComparingTo("80");
        assertThat(report.days().get(30).previous()).isNull();
        assertThat(report.days().get(30).current().gross()).isEqualByComparingTo("30");
        assertThat(report.payments()).hasSize(4);
    }

    @Test
    void crossesTheYearInSaoPauloAndKeepsFutureAndUncoveredDaysDistinct() {
        var jan1 = Instant.parse("2026-01-01T03:30:00Z");
        var withInstant = entry("tz", "tz", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT,
                null, "sub-a", "BRL", "42", "2026-01-01", "2026-01-01T02:59:59Z", "paid", CONFIRMED, "API");
        var laterToday = entry("later", "later", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT,
                null, "sub-a", "BRL", "75", "2026-01-01", "2026-01-01T03:35:00Z", "paid", CONFIRMED, "API");
        var report = service.compare(List.of(withInstant, laterToday, payment("civil", "2026-01-01", "BRL", "10")), "BRL", jan1);
        assertThat(report.previous()).isEqualTo(YearMonth.of(2025, 12));
        assertThat(report.cutoff()).isZero();
        assertThat(report.currentObserved().gross()).isNull();
        assertThat(report.days().get(30).previous().gross()).isEqualByComparingTo("42");
        assertThat(report.days().getFirst().current().dateOnly()).isEqualTo(1);
        assertThat(report.days().getFirst().current().gross()).isEqualByComparingTo("10");
        assertThat(report.days().get(1).current()).isNull();
        assertThat(report.days().get(1).previous().gross()).isNull();
        assertThat(report.chart().previous().dots()).hasSize(1);
        assertThat(report.chart().current().dots()).hasSize(1);
    }

    @Test
    void handlesNonLeapFebruaryAndDisregardsZeroValueEntries() {
        var report = service.compare(List.of(payment("free", "2025-02-28", "BRL", "0"),
                payment("confirmed", "2025-03-28", "BRL", "10")), "BRL", Instant.parse("2025-03-31T10:00:00Z"));
        assertThat(report.cutoff()).isEqualTo(28);
        assertThat(report.days().get(27).previous().gross()).isNull();
        assertThat(report.days().get(28).previous()).isNull();
        assertThat(report.previousObserved().gross()).isNull();
        assertThat(report.currentObserved().count()).isEqualTo(1);
    }

    @Test
    void separatesCurrenciesAndKeepsTheGraphDisconnectedAcrossGaps() {
        var report = service.compare(List.of(payment("a", "2024-03-01", "USD", "100"),
                payment("b", "2024-03-03", "USD", "25"), payment("c", "2024-03-03", "BRL", "30")),
                "usd", now);
        assertThat(report.currencies()).containsExactly("BRL", "USD");
        assertThat(report.currentObserved().count()).isEqualTo(2);
        assertThat(report.currentObserved().average()).isEqualByComparingTo("62.50");
        assertThat(report.chart().current().path()).isEqualTo("M22 20 M62 140");
        assertThat(report.previousObserved().gross()).isNull();
    }

    @Test
    void collapsesTheSameChargeButExcludesConflictingAmounts() {
        var duplicate = entry("another-key", "one-charge", "2", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION,
                PAYMENT, null, "sub-a", "BRL", "12.000", "2024-03-01", null, "paid", CONFIRMED, "REPORT");
        var one = payment("one-charge", "2024-03-01", "BRL", "12");
        assertThat(service.compare(List.of(one, one, duplicate), "BRL", now).currentObserved().count()).isEqualTo(1);

        var conflict = entry("conflict", "one-charge", "3", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION,
                PAYMENT, null, "sub-a", "BRL", "15", "2024-03-01", null, "paid", CONFIRMED, "REPORT");
        var report = service.compare(List.of(one, conflict), "BRL", now);
        assertThat(report.incomplete()).isTrue();
        assertThat(report.currentObserved().gross()).isNull();
    }

    @Test
    void keepsOriginalGrossFromAuditAndDoesNotInferPaymentFromReversal() {
        var original = payment("original", "2024-03-10", "BRL", "35");
        var reversed = entry("original", "original", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT,
                null, "sub-a", "BRL", "5", null, null, "refunded", CONFIRMED, "API");
        var dispute = entry("dispute", "dispute", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, ADJUSTMENT,
                "original", "sub-a", "BRL", null, "2024-03-11", null, "disputed", CONFIRMED, "API");
        var isolated = entry("isolated", "isolated", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT,
                null, "sub-a", "BRL", "900", null, null, "refunded", CONFIRMED, "API");
        when(ledger.paymentHistory(List.of("original", "isolated"))).thenReturn(Map.of("original", List.of(reversed, original)));
        var report = service.compare(List.of(reversed, dispute, isolated), "BRL", now);
        assertThat(report.currentObserved().gross()).isEqualByComparingTo("35");
        assertThat(report.currentObserved().count()).isEqualTo(1);
        assertThat(report.payments().getFirst().reversalLabel()).isEqualTo("Estorno e contestação");
        assertThat(report.refundsWithoutPayment()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"refunded, 1, 0", "charged_back, 0, 1"})
    void excludesDatedReversalWithoutIndependentProof(String status, long refunds, long disputes) {
        var reversal = entry("reversal", "reversal", "1", PaymentProviderType.MERCADO_PAGO, PaymentEnvironment.PRODUCTION,
                PAYMENT, null, "sub-a", "BRL", "900", "2024-03-12", "2024-03-12T13:00:00Z", status, CONFIRMED, "API");
        when(ledger.paymentHistory(List.of("reversal"))).thenReturn(Map.of("reversal", List.of(reversal)));

        var report = service.compare(List.of(reversal), "BRL", now);

        assertThat(report.payments()).isEmpty();
        assertThat(report.currentObserved().gross()).isNull();
        assertThat(report.currentObserved().count()).isZero();
        assertThat(report.chart()).isNull();
        assertThat(report.refundsWithoutPayment()).isEqualTo(refunds);
        assertThat(report.disputesWithoutPayment()).isEqualTo(disputes);
    }

    @Test
    void excludesOtherStagesSandboxUnlinkedAndEstimatedAmounts() {
        var excluded = List.of(
                entry("sandbox", "sandbox", "1", PaymentProviderType.EFI, PaymentEnvironment.SANDBOX, PAYMENT,
                        null, "sub-a", "BRL", "40", "2024-03-11", null, "paid", CONFIRMED, "API"),
                entry("payout", "payout", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYOUT,
                        null, "sub-a", "BRL", "40", "2024-03-11", null, "paid", CONFIRMED, "REPORT"),
                entry("orphan", "orphan", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT,
                        null, null, "BRL", "40", "2024-03-11", null, "paid", CONFIRMED, "REPORT"),
                entry("forecast", "forecast", "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT,
                        null, "sub-a", "BRL", "40", "2024-03-11", null, "paid", ESTIMATED, "REPORT"));
        var report = service.compare(excluded, "BRL", now);
        assertThat(report.payments()).isEmpty();
        assertThat(report.chart()).isNull();
        assertThat(report.currentObserved().gross()).isNull();
    }

    @Test
    void usesStripeChargeCreationAsReferenceAndPrefersAnExplicitPaymentDate() {
        var stripe = entry("stripe", "stripe", "1", PaymentProviderType.STRIPE, PaymentEnvironment.PRODUCTION, PAYMENT,
                null, "sub-a", "USD", "12", "2024-03-01", "2024-03-01T14:00:00Z", "succeeded", CONFIRMED, "API");
        var override = entry("override", "override", "1", PaymentProviderType.STRIPE, PaymentEnvironment.PRODUCTION,
                ADJUSTMENT, "stripe", "sub-a", "USD", null, "2024-03-03", null, "date_override", CONFIRMED, "REPORT");
        var provisional = service.compare(List.of(stripe), "USD", now);
        assertThat(provisional.payments()).singleElement().satisfies(p -> {
            assertThat(p.referenceDate()).isTrue();
            assertThat(p.day()).isEqualTo("2024-03-01");
        });
        var report = service.compare(List.of(stripe, override), "USD", now);
        assertThat(report.payments()).singleElement().satisfies(p -> {
            assertThat(p.dateOnly()).isTrue();
            assertThat(p.referenceDate()).isFalse();
            assertThat(p.day()).isEqualTo("2024-03-03");
        });
    }

    @Test
    void keepsUndatedPaymentsVisibleAndUsesGatewayReferenceDatesForDailyPoints() {
        var undated = payment("undated", null, "BRL", "100");
        var reference = payment("reference", null, "BRL", "30")
                .withProviderReferenceDate(LocalDate.of(2024, 3, 28));
        var report = service.compare(List.of(undated, reference), "BRL", now);

        assertThat(report.undatedCount()).isEqualTo(1);
        assertThat(report.undatedGross()).isEqualByComparingTo("100");
        assertThat(report.currentObserved().gross()).isEqualByComparingTo("30");
        assertThat(report.days().get(27).current().referenceDates()).isEqualTo(1);
        assertThat(report.chart().current().dots()).hasSize(1);
    }

    static FinancialEntry payment(String id, String date, String currency, String gross) {
        return entry(id, id, "1", PaymentProviderType.EFI, PaymentEnvironment.PRODUCTION, PAYMENT, null,
                "sub-a", currency, gross, date, null, "paid", CONFIRMED, "REPORT");
    }

    private static FinancialEntry entry(String key, String resource, String installment, PaymentProviderType provider,
                                        PaymentEnvironment environment, FinancialEntry.Stage stage, String parent,
                                        String subscription, String currency, String gross, String date, String paidAt,
                                        String status, FinancialEntry.Certainty certainty, String source) {
        LocalDate civilDate = date == null ? null : LocalDate.parse(date);
        return new FinancialEntry(key, provider, "default", environment, resource, installment, stage, parent, 1L,
                subscription, "BR", "pix", currency, gross == null ? null : new BigDecimal(gross), null, null, null,
                civilDate, stage == PAYMENT ? civilDate : null, paidAt == null ? null : Instant.parse(paidAt), status,
                certainty, source, "Evidência sintética", Instant.parse("2026-01-01T00:00:00Z"), null, null);
    }
}
