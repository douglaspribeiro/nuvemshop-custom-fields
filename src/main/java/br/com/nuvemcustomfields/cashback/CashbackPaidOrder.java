package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;

final class CashbackPaidOrder {
    private CashbackPaidOrder() {}

    sealed interface Evidence permits Merchandise, Review, CashbackRefundEvidence {}

    record Merchandise(long customerId, Amounts amounts, String email) implements Evidence {
        Merchandise(long customerId, Amounts amounts) {
            this(customerId, amounts, null);
        }
    }

    enum Review implements Evidence {
        CREDIT_CUSTOMER_SCOPE_MISSING, CREDIT_CUSTOMER_UNVERIFIED, CREDIT_DISCOUNT_UNATTRIBUTED,
        CREDIT_AMOUNTS_UNRECONCILED,
        CREDIT_CURRENCY_MISMATCH, REFUND_EVIDENCE_INCOMPLETE, REFUND_ALLOCATION_UNCERTAIN,
        REFUND_REDEMPTION_REVIEW, REFUND_CONSUMED_REVIEW
    }
}
