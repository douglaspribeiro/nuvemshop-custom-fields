package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Redemption;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackRules.Policy;
import br.com.nuvemcustomfields.cashback.CashbackRules.Settings;
import br.com.nuvemcustomfields.cashback.CashbackRules.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CashbackCalculationTest {
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Instant PAID_AT = Instant.parse("2026-12-22T10:00:00Z");
    private static final Snapshot PAID = new Snapshot(PAID_AT, "open", "paid", PAID_AT);
    private static final Settings BR_RULE = settings(BRL, "5", "10", "20");

    @Test
    void grantsOnlyOnNetPaidMerchandiseAfterProductDiscounts() {
        var rule = version(BR_RULE);
        var decision = CashbackCalculation.grant(PAID, amounts(BRL, "100", "10", Redemption.NONE_CONFIRMED),
                Optional.of(rule), true);
        assertThat(decision.eligibleBase()).isEqualTo(new BigDecimal("90.00"));
        assertThat(decision.credit()).isEqualTo(new BigDecimal("4.50"));
        assertThat(decision.outcome()).isEqualTo(Outcome.ELIGIBLE);
        assertThat(decision.rule()).isSameAs(rule);
        assertThat(decision.rule().settings().waitingDays()).isEqualTo(7);
        assertThat(decision.rule().settings().validityDays()).isEqualTo(30);
    }

    @ParameterizedTest
    @CsvSource({
            "open, pending, false", "open, authorized, false", "open, partially_paid, true",
            "cancelled, paid, true", "closed, refunded, true", "closed, partially_refunded, true",
            "open, paid, false", "unknown, paid, true"
    })
    void doesNotGrantOnOtherPaymentStates(String status, String payment, boolean hasPaidAt) {
        var snapshot = new Snapshot(PAID_AT, status, payment, hasPaidAt ? PAID_AT : null);
        var decision = CashbackCalculation.grant(snapshot, amounts(BRL, "100", "10", Redemption.NONE_CONFIRMED),
                Optional.of(version(BR_RULE)), true);
        assertThat(decision.credit()).isEqualTo(new BigDecimal("0.00"));
        assertThat(decision.outcome()).isEqualTo(Outcome.NOT_PAID);
    }

    @ParameterizedTest
    @CsvSource({
            "CASHBACK_USED, CASHBACK_USED", "UNKNOWN, REDEMPTION_UNKNOWN"
    })
    void doesNotGrantWhenMerchantDisabledEarnOnRedemptionOrAttributionIsUnknown(
            Redemption redemption, Outcome outcome) {
        var decision = CashbackCalculation.grant(PAID, amounts(BRL, "100", "10", redemption),
                Optional.of(version(BR_RULE)), false);
        assertThat(decision.credit()).isEqualTo(new BigDecimal("0.00"));
        assertThat(decision.outcome()).isEqualTo(outcome);
    }

    @Test
    void grantsNormallyOnCashbackPaidOrderWhenMerchantAcceptsIt() {
        var decision = CashbackCalculation.grant(PAID, amounts(BRL, "100", "10", Redemption.CASHBACK_USED),
                Optional.of(version(BR_RULE)), true);
        assertThat(decision.outcome()).isEqualTo(Outcome.ELIGIBLE);
        assertThat(decision.eligibleBase()).isEqualTo(new BigDecimal("90.00"));
        assertThat(decision.credit()).isEqualTo(new BigDecimal("4.50"));
        // Atribuição desconhecida continua sem conceder, mesmo aceitando.
        var unknown = CashbackCalculation.grant(PAID, amounts(BRL, "100", "10", Redemption.UNKNOWN),
                Optional.of(version(BR_RULE)), true);
        assertThat(unknown.outcome()).isEqualTo(Outcome.REDEMPTION_UNKNOWN);
        assertThat(unknown.credit()).isEqualTo(new BigDecimal("0.00"));
    }

    @Test
    void respectsTheInclusiveMinimumOnTheProductBaseAndNoCreditAfterFullDiscount() {
        var rule = Optional.of(version(BR_RULE));
        assertThat(CashbackCalculation.grant(PAID, amounts(BRL, "100", "90", Redemption.NONE_CONFIRMED), rule, true)
                .credit()).isEqualTo(new BigDecimal("0.50"));
        var below = CashbackCalculation.grant(PAID, amounts(BRL, "100", "90.01", Redemption.NONE_CONFIRMED), rule, true);
        assertThat(below.outcome()).isEqualTo(Outcome.BELOW_MINIMUM);
        assertThat(below.credit()).isEqualTo(new BigDecimal("0.00"));
        var noMinimum = version(settings(BRL, "5", "0", "20"));
        var free = CashbackCalculation.grant(PAID, amounts(BRL, "100", "100", Redemption.NONE_CONFIRMED),
                Optional.of(noMinimum), true);
        assertThat(free.outcome()).isEqualTo(Outcome.ZERO_CREDIT);
        assertThat(free.credit()).isEqualTo(new BigDecimal("0.00"));
    }

    @ParameterizedTest
    @CsvSource({"BRL, 99.99, 4.99", "ARS, 99.99, 4.99", "MXN, 99.99, 4.99", "COP, 99.99, 4.99", "CLP, 99, 4"})
    void roundsCreditDownToTheOrderCurrencyMinorUnit(String code, String products, String expected) {
        Currency currency = Currency.getInstance(code);
        var rule = version(settings(currency, "5", "0", "20"));
        var result = CashbackCalculation.grant(PAID, amounts(currency, products, "0", Redemption.NONE_CONFIRMED),
                Optional.of(rule), true);
        assertThat(result.credit()).isEqualTo(new BigDecimal(expected));
    }

    @Test
    void failsClosedWithoutAVersionOrForADifferentCurrency() {
        var amounts = amounts(BRL, "100", "10", Redemption.NONE_CONFIRMED);
        var missing = CashbackCalculation.grant(PAID, amounts, Optional.empty(), true);
        var other = version(settings(Currency.getInstance("MXN"), "5", "10", "20"));
        var mismatch = CashbackCalculation.grant(PAID, amounts, Optional.of(other), true);
        assertThat(missing.outcome()).isEqualTo(Outcome.NO_RULE);
        assertThat(mismatch.outcome()).isEqualTo(Outcome.CURRENCY_MISMATCH);
        assertThat(missing.credit()).isEqualTo(new BigDecimal("0.00"));
        assertThat(mismatch.credit()).isEqualTo(new BigDecimal("0.00"));
        assertThat(CashbackCalculation.redemptionCeiling(other.settings(), BRL, decimal("100"), decimal("50")))
                .isEqualTo(new BigDecimal("0.00"));
    }

    @Test
    void capsRedemptionByBalanceMinimumAndPercentageWithoutRoundingUp() {
        var fifty = decimal("50");
        var twenty = decimal("20.00");
        assertThat(CashbackCalculation.redemptionCeiling(BR_RULE, BRL, decimal("100"), fifty)).isEqualTo(twenty);
        assertThat(fifty.subtract(twenty)).isEqualTo(decimal("30.00"));
        assertThat(CashbackCalculation.minimumBaseForDiscount(BR_RULE, twenty)).contains(decimal("100.00"));
        assertThat(CashbackCalculation.redemptionCeiling(BR_RULE, BRL, decimal("90"), fifty))
                .isEqualTo(decimal("18.00"));
        assertThat(CashbackCalculation.redemptionCeiling(BR_RULE, BRL, decimal("99.99"), fifty))
                .isEqualTo(decimal("19.99"));
        assertThat(CashbackCalculation.redemptionCeiling(BR_RULE, BRL, decimal("100"), decimal("10.75")))
                .isEqualTo(decimal("10.75"));
        assertThat(CashbackCalculation.redemptionCeiling(BR_RULE, BRL, decimal("9.99"), fifty))
                .isEqualTo(decimal("0.00"));
        assertThat(CashbackCalculation.minimumBaseForDiscount(settings(BRL, "5", "10", "3"), decimal("1")))
                .contains(decimal("33.34"));
        assertThat(CashbackCalculation.minimumBaseForDiscount(BR_RULE, decimal("1"))).contains(decimal("10.00"));
        assertThat(CashbackCalculation.minimumBaseForDiscount(settings(BRL, "5", "10", "0"), twenty)).isEmpty();
    }

    @Test
    void rejectsInvalidValuesRatherThanGuessingMeaningOrRoundingInput() {
        assertThatThrownBy(() -> amounts(BRL, "10", "10.01", Redemption.NONE_CONFIRMED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> amounts(BRL, "10", "-1", Redemption.NONE_CONFIRMED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> amounts(BRL, "10", "0.001", Redemption.NONE_CONFIRMED))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> settings(BRL, "100.0001", "10", "20"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> settings(BRL, "5", "10", "-1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Settings(BRL, decimal("5"), decimal("10"), -1, 30, decimal("20")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Settings(BRL, decimal("5"), decimal("10"), 7, 0, decimal("20")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Amounts amounts(Currency currency, String products, String discounts, Redemption redemption) {
        return new Amounts(currency, decimal(products), decimal(discounts), decimal("15"), decimal("5"), redemption);
    }

    private static Settings settings(Currency currency, String percent, String minimum, String cap) {
        return new Settings(currency, decimal(percent), decimal(minimum), 7, 30, decimal(cap));
    }

    private static Version version(Settings settings) {
        return new Version(new Installation("721", 991, 2), 1, PAID_AT.minusSeconds(1),
                Policy.NET_MERCHANDISE_NO_CASHBACK, settings);
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }
}
