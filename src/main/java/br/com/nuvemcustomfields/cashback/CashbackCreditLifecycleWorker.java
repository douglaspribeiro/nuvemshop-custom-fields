package br.com.nuvemcustomfields.cashback;

import java.time.Clock;
import org.springframework.scheduling.annotation.Scheduled;

final class CashbackCreditLifecycleWorker {
    private static final int MAX_TRANSITIONS_PER_TICK = 50;

    private final CashbackLedger ledger;
    private final Clock clock;

    CashbackCreditLifecycleWorker(CashbackLedger ledger, Clock clock) {
        this.ledger = ledger;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    void processDueCredits() {
        for (int processed = 0; processed < MAX_TRANSITIONS_PER_TICK; processed++) {
            if (!ledger.advanceNext(clock.instant())) {
                return;
            }
        }
    }
}
