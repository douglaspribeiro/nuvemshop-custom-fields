package br.com.nuvemcustomfields.finance;

import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

import static br.com.nuvemcustomfields.finance.FinancialEntry.Certainty.CONFIRMED;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Certainty.PROVIDER;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Stage.ADJUSTMENT;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Stage.PAYMENT;

@Service
public class ConfirmedPaymentComparison {
    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final Set<String> PAID = Set.of("paid", "approved", "succeeded", "successful", "confirmed", "captured");
    private static final Set<String> REFUNDS = Set.of("refund", "refunded", "partialrefund", "partiallyrefunded");
    private static final Set<String> DISPUTES = Set.of("dispute", "disputed", "chargeback", "chargedback", "contested", "inmediation");

    private final FinancialLedger ledger;

    public ConfirmedPaymentComparison(FinancialLedger ledger) {
        this.ledger = ledger;
    }

    public Comparison compare(List<FinancialEntry> entries, String requestedCurrency, Instant now) {
        LocalDate today = now.atZone(ZONE).toLocalDate();
        YearMonth current = YearMonth.from(today);
        YearMonth previous = current.minusMonths(1);
        LocalDate first = previous.atDay(1);
        var adjustments = entries.stream()
                .filter(e -> production(e) && e.stage() == ADJUSTMENT && e.parentKey() != null && documented(e))
                .collect(Collectors.groupingBy(FinancialEntry::parentKey));
        var payments = entries.stream().filter(e -> production(e) && e.stage() == PAYMENT)
                .filter(e -> e.subscriptionId() != null && !e.subscriptionId().isBlank())
                .filter(ConfirmedPaymentComparison::documented)
                .toList();
        var history = ledger.paymentHistory(payments.stream().filter(e -> reversal(e.status()) != Reversal.NONE)
                .map(FinancialEntry::key).filter(Objects::nonNull).distinct().toList());
        var charges = payments.stream().collect(Collectors.groupingBy(Charge::from));

        var accepted = new ArrayList<Payment>();
        var incomplete = new ArrayList<Unverified>();
        for (var records : charges.values()) {
            var candidates = new ArrayList<Payment>();
            Reversal reversals = Reversal.NONE;
            for (FinancialEntry entry : records) {
                var related = adjustments.getOrDefault(entry.key(), List.of());
                reversals = reversals.combine(reversal(entry.status()));
                for (var adjustment : related) {
                    if (adjustment.provider() == entry.provider() && adjustment.account().equals(entry.account())) {
                        reversals = reversals.combine(reversal(adjustment.status()));
                    }
                }
                var prior = history.getOrDefault(entry.key(), List.of());
                // A reversal can annotate the charge, but only a payment snapshot can prove the original gross.
                prior.stream().map(e -> confirmedPayment(e, related, now))
                        .flatMap(Optional::stream).findFirst()
                        .or(() -> confirmedPayment(entry, related, now))
                        .ifPresent(candidates::add);
            }
            if (candidates.isEmpty()) {
                if (reversals != Reversal.NONE || records.stream().anyMatch(e -> PAID.contains(status(e.status())))) {
                    incomplete.add(new Unverified(records, reversals));
                }
                continue;
            }
            var payment = candidates.stream()
                    .min(Comparator.comparing((Payment p) -> p.day() == null)
                            .thenComparing(Payment::referenceDate).thenComparing(Payment::key))
                    .orElseThrow();
            if (candidates.stream().anyMatch(p -> !payment.sameFacts(p))) {
                incomplete.add(new Unverified(records, reversals));
                continue;
            }
            // Read the current ledger entry for reconciliation even when proof came from its audit history.
            accepted.add(new Payment(payment.key(), payment.currency(), payment.day(), payment.gross(),
                    payment.dateOnly(), payment.referenceDate(), reversals));
        }

        var currencies = new TreeSet<String>();
        accepted.stream().filter(p -> p.day() == null || !p.day().isBefore(first)).map(Payment::currency).forEach(currencies::add);
        incomplete.stream().flatMap(c -> c.entries().stream()).filter(e -> relevant(e, first, now)).map(FinancialEntry::currency).filter(Objects::nonNull).forEach(currencies::add);
        String currency = requestedCurrency == null ? null : requestedCurrency.strip().toUpperCase(Locale.ROOT);
        if (!currencies.contains(Objects.toString(currency, ""))) currency = currencies.isEmpty() ? null : currencies.first();
        String selectedCurrency = currency;
        var selected = accepted.stream()
                .filter(p -> p.currency().equals(selectedCurrency) && (p.day() == null || !p.day().isBefore(first)))
                .sorted(Comparator.comparing(Payment::day, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Payment::key)).toList();
        var dated = selected.stream().filter(p -> p.day() != null).toList();
        var undated = selected.stream().filter(p -> p.day() == null).toList();
        var byDay = dated.stream().collect(Collectors.groupingBy(Payment::day));
        var days = new ArrayList<Day>();
        int lastDay = Math.max(previous.lengthOfMonth(), today.getDayOfMonth());
        for (int n = 1; n <= lastDay; n++) {
            days.add(new Day(n, n <= previous.lengthOfMonth() ? point(previous.atDay(n), byDay) : null,
                    n <= today.getDayOfMonth() ? point(current.atDay(n), byDay) : null));
        }
        int cutoff = Math.min(today.getDayOfMonth() - 1, previous.lengthOfMonth());
        var gaps = incomplete.stream().filter(charge -> charge.entries().stream().anyMatch(e ->
                (e.currency() == null || e.currency().equals(selectedCurrency)) && relevant(e, first, now))).toList();
        return new Comparison(List.copyOf(currencies), currency, previous, current, today, cutoff, List.copyOf(days),
                observedThrough(dated, previous, cutoff), observedThrough(dated, current, cutoff),
                chart(days), selected, undated.size(), sum(undated), !gaps.isEmpty(),
                gaps.stream().filter(c -> c.reversal().hasRefund()).count(),
                gaps.stream().filter(c -> c.reversal().hasDispute()).count());
    }

    private static boolean relevant(FinancialEntry entry, LocalDate first, Instant now) {
        LocalDate date = entry.paidAt() == null ? entry.paidDate() : entry.paidAt().atZone(ZONE).toLocalDate();
        if (entry.paidAt() != null && entry.paidAt().isAfter(now)) return false;
        return date == null || !date.isBefore(first) && !date.isAfter(now.atZone(ZONE).toLocalDate());
    }

    private static Optional<Payment> confirmedPayment(FinancialEntry entry, List<FinancialEntry> adjustments, Instant now) {
        if (!PAID.contains(status(entry.status())) || !documented(entry) || entry.certainty() != CONFIRMED
                || !known(entry.amountCertainty()) || entry.gross() == null || entry.gross().signum() <= 0
                || entry.currency() == null || entry.key() == null) {
            return Optional.empty();
        }
        // Older Stripe rows record charge creation in the payment fields.
        boolean stripeCreation = entry.provider() == PaymentProviderType.STRIPE && "API".equals(entry.source());
        Instant instant = stripeCreation ? null : entry.paidAt();
        var projected = FinancialAgenda.project(entry, adjustments);
        boolean documentedOverride = adjustments.stream().anyMatch(a -> "date_override".equals(a.status())
                && a.provider() == entry.provider() && a.account().equals(entry.account())
                && a.date() != null && Set.of("MANUAL", "REPORT").contains(a.source()));
        LocalDate date = instant == null
                ? (!stripeCreation || documentedOverride) && known(projected.dateCertainty()) ? projected.paidDate() : null
                : instant.atZone(ZONE).toLocalDate();
        boolean referenceDate = false;
        if (date == null) {
            if (stripeCreation && entry.paidAt() != null) {
                if (entry.paidAt().isAfter(now)) return Optional.empty();
                date = entry.paidAt().atZone(ZONE).toLocalDate();
            } else {
                date = entry.dateCertainty() == PROVIDER || stripeCreation ? entry.date() : null;
                if (date == null) date = entry.postedDate();
            }
            referenceDate = date != null;
        }
        if (instant != null && instant.isAfter(now) || date != null && date.isAfter(now.atZone(ZONE).toLocalDate())) {
            return Optional.empty();
        }
        return Optional.of(new Payment(entry.key(), entry.currency(), date, entry.gross(),
                date != null && instant == null && !referenceDate, referenceDate, Reversal.NONE));
    }

    private static boolean production(FinancialEntry entry) {
        return entry.environment() == PaymentEnvironment.PRODUCTION && entry.provider() != PaymentProviderType.DODO_TEST;
    }

    private static boolean documented(FinancialEntry entry) {
        return Set.of("API", "WEBHOOK", "REPORT", "MANUAL").contains(entry.source())
                && entry.evidence() != null && !entry.evidence().isBlank();
    }

    private static boolean known(FinancialEntry.Certainty certainty) {
        return certainty == CONFIRMED || certainty == PROVIDER;
    }

    private static String status(String value) {
        return value.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    }

    private static Reversal reversal(String value) {
        var normalized = status(value);
        if (REFUNDS.contains(normalized)) return Reversal.REFUND;
        if (DISPUTES.contains(normalized)) return Reversal.DISPUTE;
        return Reversal.NONE;
    }

    private static Point point(LocalDate date, Map<LocalDate, List<Payment>> byDay) {
        var payments = byDay.getOrDefault(date, List.of());
        return new Point(date, sum(payments), payments.size(),
                payments.stream().filter(Payment::dateOnly).count(),
                payments.stream().filter(Payment::referenceDate).count(),
                payments.stream().filter(p -> p.reversal().hasRefund()).count(),
                payments.stream().filter(p -> p.reversal().hasDispute()).count());
    }

    private static Observed observedThrough(List<Payment> payments, YearMonth month, int cutoff) {
        var closed = payments.stream().filter(p -> YearMonth.from(p.day()).equals(month)
                && p.day().getDayOfMonth() <= cutoff).toList();
        var gross = sum(closed);
        return new Observed(gross, closed.size(), gross == null ? null
                : gross.divide(BigDecimal.valueOf(closed.size()), Math.max(2, gross.stripTrailingZeros().scale()), RoundingMode.HALF_UP));
    }

    private static BigDecimal sum(List<Payment> payments) {
        return payments.isEmpty() ? null : payments.stream().map(Payment::gross).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static Chart chart(List<Day> days) {
        var max = days.stream().flatMap(day -> java.util.stream.Stream.of(day.previous(), day.current()))
                .filter(Objects::nonNull).map(Point::gross).filter(Objects::nonNull)
                .max(BigDecimal::compareTo).orElse(null);
        return max == null ? null : new Chart(max, series(days, false, max), series(days, true, max));
    }

    private static Series series(List<Day> days, boolean current, BigDecimal max) {
        var path = new StringJoiner(" ");
        var dots = new ArrayList<Dot>();
        boolean adjacent = false;
        for (var day : days) {
            var point = current ? day.current() : day.previous();
            if (point == null || point.gross() == null) {
                adjacent = false;
                continue;
            }
            int x = 22 + (day.number() - 1) * 20;
            int y = 180 - point.gross().multiply(BigDecimal.valueOf(160)).divide(max, 0, RoundingMode.HALF_UP).intValueExact();
            path.add((adjacent ? "L" : "M") + x + " " + y);
            dots.add(new Dot(x, y));
            adjacent = true;
        }
        return new Series(path.toString(), List.copyOf(dots));
    }

    enum Reversal {
        NONE, REFUND, DISPUTE, BOTH;
        boolean hasRefund() { return this == REFUND || this == BOTH; }
        boolean hasDispute() { return this == DISPUTE || this == BOTH; }
        Reversal combine(Reversal other) {
            if (this == NONE || this == other) return other;
            return other == NONE ? this : BOTH;
        }
    }

    private record Unverified(List<FinancialEntry> entries, Reversal reversal) {}

    private record Charge(PaymentProviderType provider, String account, String resourceId) {
        static Charge from(FinancialEntry entry) {
            return new Charge(entry.provider(), entry.account(), entry.resourceId());
        }
    }

    public record Payment(String key, String currency, LocalDate day, BigDecimal gross, boolean dateOnly,
                          boolean referenceDate, Reversal reversal) {
        boolean sameFacts(Payment other) {
            return currency.equals(other.currency) && gross.compareTo(other.gross) == 0
                    && (day == null || other.day == null || referenceDate != other.referenceDate || day.equals(other.day));
        }
        public String reversalLabel() {
            return switch (reversal) {
                case NONE -> "—";
                case REFUND -> "Estorno";
                case DISPUTE -> "Contestação";
                case BOTH -> "Estorno e contestação";
            };
        }
    }

    public record Point(LocalDate date, BigDecimal gross, int count, long dateOnly, long referenceDates, long refunds, long disputes) {}
    public record Day(int number, Point previous, Point current) {}
    public record Observed(BigDecimal gross, int count, BigDecimal average) {}
    public record Dot(int x, int y) {}
    public record Series(String path, List<Dot> dots) {}
    public record Chart(BigDecimal maximum, Series previous, Series current) {}
    public record Comparison(List<String> currencies, String currency, YearMonth previous, YearMonth current,
                             LocalDate today, int cutoff, List<Day> days, Observed previousObserved,
                             Observed currentObserved, Chart chart, List<Payment> payments,
                             int undatedCount, BigDecimal undatedGross, boolean incomplete,
                             long refundsWithoutPayment, long disputesWithoutPayment) {}
}
