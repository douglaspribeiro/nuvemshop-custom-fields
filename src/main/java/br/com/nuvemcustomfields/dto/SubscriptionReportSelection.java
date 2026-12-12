package br.com.nuvemcustomfields.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

public record SubscriptionReportSelection(Period period, List<SubscriptionReportRow> rows,
                                          Map<String, BigDecimal> mrrByCurrency, long withoutDate) {
    public static SubscriptionReportSelection from(List<SubscriptionReportRow> all, Period period) {
        var rows = new ArrayList<SubscriptionReportRow>();
        var totals = new TreeMap<String, BigDecimal>();
        long withoutDate = 0;
        for (var row : all) {
            var date = period.axis().date.apply(row);
            if (date == null) withoutDate++;
            if (!period.includes(date)) continue;
            rows.add(row);
            if (row.mrrAmount() != null) {
                totals.merge(row.currency().strip().toUpperCase(Locale.ROOT), row.mrrAmount(), BigDecimal::add);
            }
        }
        return new SubscriptionReportSelection(period, List.copyOf(rows), Collections.unmodifiableMap(totals), withoutDate);
    }

    public record Period(Axis axis, LocalDate from, LocalDate to) {
        public boolean applied() { return from != null || to != null; }

        private boolean includes(LocalDate date) {
            return !applied() || (date != null && (from == null || !date.isBefore(from))
                    && (to == null || !date.isAfter(to)));
        }
    }

    public enum Axis {
        NEXT_CHARGE("Próxima cobrança registrada", SubscriptionReportRow::nextPaymentDate),
        LAST_SYNC("Última sincronização registrada", SubscriptionReportRow::lastSyncedDate);

        private final String label;
        private final Function<SubscriptionReportRow, LocalDate> date;

        Axis(String label, Function<SubscriptionReportRow, LocalDate> date) {
            this.label = label;
            this.date = date;
        }

        public String getLabel() { return label; }
    }
}
