package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackRules.Settings;
import br.com.nuvemcustomfields.cashback.CashbackRules.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;

final class CashbackCalculation {
    private CashbackCalculation() {}

    enum Redemption {
        NONE_CONFIRMED, CASHBACK_USED, UNKNOWN
    }

    enum Outcome {
        ELIGIBLE, NOT_PAID, NO_RULE, CURRENCY_MISMATCH, CASHBACK_USED,
        REDEMPTION_UNKNOWN, BELOW_MINIMUM, ZERO_CREDIT
    }

    // Values after allocating all discounts to their components. Neither shipping nor
    // interest belongs to merchandise. UNKNOWN covers attribution that cannot be proven.
    record Amounts(Currency currency, BigDecimal products, BigDecimal productDiscounts,
            BigDecimal shipping, BigDecimal interest, Redemption redemption) {
        Amounts {
            products = money(products, currency);
            productDiscounts = money(productDiscounts, currency);
            shipping = money(shipping, currency);
            interest = money(interest, currency);
            Objects.requireNonNull(redemption);
            if (productDiscounts.compareTo(products) > 0) {
                throw new IllegalArgumentException("Desconto dos produtos excede seu valor");
            }
        }

        BigDecimal productBase() {
            return products.subtract(productDiscounts);
        }
    }

    record Grant(Currency currency, BigDecimal eligibleBase, BigDecimal credit, Outcome outcome, Version rule) {}

    static boolean confirmedPayment(Snapshot payment) {
        return payment.paidAt() != null
                && "paid".equals(payment.paymentStatus())
                && ("open".equals(payment.status()) || "closed".equals(payment.status()));
    }

    static Grant grant(Snapshot payment, Amounts amounts, Optional<Version> applicable,
                       boolean earnOnRedemption) {
        var base = amounts.productBase();
        var rule = applicable.orElse(null);
        var outcome = eligibility(payment, amounts, rule, earnOnRedemption);
        var credit = BigDecimal.ZERO.setScale(base.scale());
        if (outcome == Outcome.ELIGIBLE) {
            credit = percentageOf(base, rule.settings().earnPercent());
            if (credit.signum() == 0) {
                outcome = Outcome.ZERO_CREDIT;
            }
        }
        return new Grant(amounts.currency(), base, credit, outcome, rule);
    }

    private static Outcome eligibility(Snapshot payment, Amounts amounts, Version rule,
            boolean earnOnRedemption) {
        if (!confirmedPayment(payment)) {
            return Outcome.NOT_PAID;
        }
        if (rule == null) {
            return Outcome.NO_RULE;
        }
        if (!amounts.currency().equals(rule.settings().currency())) {
            return Outcome.CURRENCY_MISMATCH;
        }
        // Pedido pago com cashback só gera novo cashback se o lojista aceita
        // (configuração da loja, padrão sim). Atribuição desconhecida nunca
        // concede, mesmo com a configuração ligada.
        if (amounts.redemption() == Redemption.CASHBACK_USED && !earnOnRedemption) {
            return Outcome.CASHBACK_USED;
        }
        if (amounts.redemption() == Redemption.UNKNOWN) {
            return Outcome.REDEMPTION_UNKNOWN;
        }
        return amounts.productBase().compareTo(rule.settings().minimumProducts()) < 0
                ? Outcome.BELOW_MINIMUM : Outcome.ELIGIBLE;
    }

    // Calculates a ceiling only. A positive result grants no permission to redeem.
    static BigDecimal redemptionCeiling(Settings rule, Currency currency, BigDecimal productBase,
            BigDecimal availableBalance) {
        BigDecimal base = money(productBase, currency);
        BigDecimal balance = money(availableBalance, currency);
        if (!currency.equals(rule.currency()) || base.compareTo(rule.minimumProducts()) < 0) {
            return BigDecimal.ZERO.setScale(base.scale());
        }
        return percentageOf(base, rule.redemptionCapPercent()).min(balance);
    }

    static Optional<BigDecimal> minimumBaseForDiscount(Settings rule, BigDecimal amount) {
        BigDecimal discount = money(amount, rule.currency());
        if (discount.signum() == 0 || rule.redemptionCapPercent().signum() == 0) {
            return Optional.empty();
        }
        BigDecimal required = discount.movePointRight(2)
                .divide(rule.redemptionCapPercent(), discount.scale(), RoundingMode.CEILING);
        return Optional.of(required.max(rule.minimumProducts()));
    }

    private static BigDecimal percentageOf(BigDecimal base, BigDecimal percent) {
        return base.multiply(percent).movePointLeft(2).setScale(base.scale(), RoundingMode.DOWN);
    }

    static BigDecimal money(BigDecimal amount, Currency currency) {
        int digits = currency.getDefaultFractionDigits();
        if (digits < 0 || digits > 4 || amount.signum() < 0) {
            throw new IllegalArgumentException("Valor ou moeda inválida para Cashback");
        }
        BigDecimal normalized = amount.setScale(digits, RoundingMode.UNNECESSARY);
        if (normalized.precision() - normalized.scale() > 15) {
            throw new IllegalArgumentException("Valor excede o limite para Cashback");
        }
        return normalized;
    }
}
