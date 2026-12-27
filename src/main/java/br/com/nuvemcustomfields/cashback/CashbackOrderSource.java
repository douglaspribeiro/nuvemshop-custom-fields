package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;

interface CashbackOrderSource {
    // Resolve local job IDs and the protected credential in this platform's installation.
    OrderSession open(Claim job, String protectedCredential);

    interface OrderSession {
        Reading read(boolean assessCredit, boolean canReadCustomers);
        CashbackRefundEvidence refunds(String currency);
    }

    record Reading(Snapshot snapshot, Evidence credit) {}

    final class Unavailable extends RuntimeException {
        private final Failure failure;

        Unavailable(Failure failure, RuntimeException cause) {
            super(cause);
            this.failure = failure;
        }

        Failure failure() {
            return failure;
        }
    }
}
