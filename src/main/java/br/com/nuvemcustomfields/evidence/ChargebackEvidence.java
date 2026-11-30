package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.entity.PaymentProviderType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public final class ChargebackEvidence {
    static final int MAX_DAYS = 93;
    static final int ROWS_PER_SOURCE = 200;

    private ChargebackEvidence() {}

    public record Filter(long storeId, PaymentProviderType provider, String charge, LocalDate from, LocalDate to) {
        public Filter {
            if (storeId <= 0 || provider == null || charge == null || !charge.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,119}")
                    || charge.replaceAll("[.:-]", "").matches("[0-9]{13,19}")) {
                throw new InvalidFilter("filter");
            }
            if (from == null || to == null || from.getYear() < 1970 || to.getYear() > 9998
                    || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
                throw new InvalidFilter("dates");
            }
        }
    }

    public enum Source {
        FINANCE, WEBHOOK, INTERNAL_NOTIFICATION, RENEWAL_FAILURE_EMAIL, AUDIT, ORDERS
    }

    public enum DateBasis {
        LEDGER_DATE, LEDGER_OBSERVED, WEBHOOK_RECEIVED, QUEUE_CREATED, EMAIL_COMPLETED, ACTIVITY, ORDER_CREATED
    }

    public enum Gap {
        ACCEPTANCE, PAYER, DOCUMENTS, MERCHANT_COMMUNICATION, NO_FINANCE, NO_WEBHOOK, NO_INTERNAL_NOTIFICATION,
        NO_RENEWAL_FAILURE_EMAIL, NO_AUDIT, NO_ORDERS, COVERAGE, TRUNCATED
    }

    public record Row(Source source, DateBasis dateBasis, String date, String recordId, String type, String state,
                      String origin, String environment, BigDecimal amount, String currency, Long personalizedItems) {}

    static final class InvalidFilter extends IllegalArgumentException {
        InvalidFilter(String key) {
            super(key);
        }
    }
}
