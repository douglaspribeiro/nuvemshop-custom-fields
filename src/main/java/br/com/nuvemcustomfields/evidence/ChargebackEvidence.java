package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public final class ChargebackEvidence {
    static final int MAX_DAYS = 93;
    static final int ROWS_PER_SOURCE = 200;

    private ChargebackEvidence() {}

    public record Filter(long storeId, PaymentProviderType provider, PaymentEnvironment environment, String charge, LocalDate from, LocalDate to) {
        public Filter {
            if (storeId <= 0 || provider == null || environment == null || charge == null || !charge.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,119}")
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
        FINANCE, WEBHOOK, AUDIT, ORDERS
    }

    public enum DateBasis {
        LEDGER_DATE, LEDGER_OBSERVED, WEBHOOK_RECEIVED, ACTIVITY, ORDER_CREATED
    }

    public enum Gap {
        ACCEPTANCE, PAYER, DOCUMENTS, COMMUNICATION_ENVIRONMENT_UNKNOWN, NO_FINANCE, NO_WEBHOOK, NO_AUDIT, NO_ORDERS, COVERAGE, TRUNCATED,
        AMBIGUOUS_ACCOUNT, DISPUTE_REASON_AND_DEADLINE, DISPUTE_DECISION_AND_OUTCOME, NO_TRIAGE_MOVEMENTS
    }

    public enum Movement {
        DISPUTE, REFUND
    }

    public record Row(Source source, DateBasis dateBasis, String date, String recordId, String type, String state,
                      String origin, String environment, BigDecimal amount, String currency, Long personalizedItems, Movement movement) {}

    static final class InvalidFilter extends IllegalArgumentException {
        InvalidFilter(String key) {
            super(key);
        }
    }
}
