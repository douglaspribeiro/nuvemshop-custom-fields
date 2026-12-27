package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

record CashbackRefundEvidence(String currencyCode, List<Entry> entries) implements Evidence {
    static boolean applies(Snapshot order) {
        return "cancelled".equals(order.status()) || "refunded".equals(order.paymentStatus())
                || "partially_refunded".equals(order.paymentStatus()) || "voided".equals(order.paymentStatus());
    }

    static boolean requiresHistory(Snapshot order) {
        return order.paidAt() != null || "refunded".equals(order.paymentStatus())
                || "partially_refunded".equals(order.paymentStatus());
    }

    // Match the history's denomination to the original, independently verified payment.
    Optional<BigDecimal> refunded(Currency currency, BigDecimal captured, Snapshot snapshot) {
        return refundedBefore(currency, captured, snapshot, Instant.MAX);
    }

    Optional<BigDecimal> refundedBefore(Currency currency, BigDecimal captured, Snapshot snapshot, Instant cutoff) {
        if (captured == null || captured.signum() <= 0 || !currency.getCurrencyCode().equals(currencyCode)
                || entries == null || entries.isEmpty()) {
            return Optional.empty();
        }
        BigDecimal payment = null;
        BigDecimal refunded = BigDecimal.ZERO;
        Instant paymentAt = null;
        Instant firstRefundAt = null;
        var refunds = new HashSet<Confirmed>();
        try {
            for (Entry entry : entries) {
                if (entry == null || entry.paidDiff() == null
                        || !entry.paidDiff().matches("-?[0-9]{1,19}(\\.[0-9]{1,4})?")) {
                    return Optional.empty();
                }
                var value = new BigDecimal(entry.paidDiff()).stripTrailingZeros();
                if (!"PAID".equals(entry.status())) {
                    if (value.signum() != 0 || !("PENDING".equals(entry.status()) || "CANCELLED".equals(entry.status()))) {
                        return Optional.empty();
                    }
                    continue;
                }
                if (value.signum() == 0 || entry.closedAt() == null) {
                    return Optional.empty();
                }
                Instant closed = CashbackOrderWorker.parseTimestamp(entry.closedAt());
                if (closed.isAfter(snapshot.version())) {
                    return Optional.empty();
                }
                if (value.signum() > 0) {
                    if (payment != null) {
                        return Optional.empty();
                    }
                    payment = value;
                    paymentAt = closed;
                } else {
                    if (!refunds.add(new Confirmed(closed, value))) {
                        return Optional.empty();
                    }
                    refunded = refunded.subtract(value);
                    if (firstRefundAt == null || closed.isBefore(firstRefundAt)) {
                        firstRefundAt = closed;
                    }
                }
            }
            if (payment == null || firstRefundAt == null || firstRefundAt.isBefore(paymentAt)
                    || refunded.compareTo(payment) > 0) {
                return Optional.empty();
            }
            int minorDigits = currency.getDefaultFractionDigits();
            if (payment.compareTo(captured) != 0) {
                if (payment.movePointLeft(minorDigits).compareTo(captured) != 0
                        || payment.scale() > 0 || refunds.stream().anyMatch(refund -> refund.value().scale() > 0)) {
                    return Optional.empty();
                }
                refunded = refunded.movePointLeft(minorDigits);
            }
            if ("refunded".equals(snapshot.paymentStatus()) && refunded.compareTo(captured) != 0) {
                return Optional.empty();
            }
            var before = refunds.stream().filter(refund -> refund.at().isBefore(cutoff))
                    .map(Confirmed::value).reduce(BigDecimal.ZERO, BigDecimal::subtract);
            if (payment.compareTo(captured) != 0) {
                before = before.movePointLeft(minorDigits);
            }
            return Optional.of(CashbackCalculation.money(before, currency));
        } catch (IllegalArgumentException | ArithmeticException | DateTimeParseException ex) {
            return Optional.empty();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Entry(String status, @JsonProperty("total_paid_diff") String paidDiff,
            @JsonProperty("closed_at") String closedAt) {}

    private record Confirmed(Instant at, BigDecimal value) {}
}
