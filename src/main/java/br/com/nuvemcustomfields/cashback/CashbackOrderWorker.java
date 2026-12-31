package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderSource.OrderSession;
import br.com.nuvemcustomfields.cashback.CashbackOrderSource.Reading;
import java.time.Clock;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;

final class CashbackOrderWorker {
    private final CashbackOrderQueue queue;
    private final CashbackOrderSource source;
    private final Clock clock;
    private final boolean creditsEnabled;
    private final CashbackCheckoutSettlementService checkoutSettlement;

    CashbackOrderWorker(CashbackOrderQueue queue, CashbackOrderSource source, Clock clock, boolean creditsEnabled) {
        this(queue, source, clock, creditsEnabled, null);
    }

    CashbackOrderWorker(CashbackOrderQueue queue, CashbackOrderSource source, Clock clock, boolean creditsEnabled,
            CashbackCheckoutSettlementService checkoutSettlement) {
        this.queue = queue;
        this.source = source;
        this.clock = clock;
        this.creditsEnabled = creditsEnabled;
        this.checkoutSettlement = checkoutSettlement;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    public void processNext() {
        queue.claim().ifPresent(this::process);
    }

    private void process(Claim job) {
        var credential = queue.credential(job);
        if (credential.isEmpty()) {
            queue.finish(job, null, new Failure("OLD_INSTALLATION", false, null));
            return;
        }
        var access = credential.get();
        Instant resume = access.pauseUntil(clock.instant());
        if (resume != null) {
            queue.defer(job, resume);
            return;
        }
        OrderSession order;
        try {
            order = source.open(job, access.ciphertext());
        } catch (IllegalStateException ex) {
            queue.finish(job, null, new Failure("TOKEN_UNAVAILABLE", false, null));
            return;
        }

        Reading reading;
        try {
            reading = order.read(creditsEnabled, access.canReadCustomers());
            if (reading.credit() instanceof CashbackRefundEvidence refund
                    && CashbackRefundEvidence.requiresHistory(reading.snapshot())) {
                // A pause or revocation may have arrived while the order request was in flight.
                var current = queue.credential(job);
                if (current.isEmpty()) {
                    queue.finish(job, null, new Failure("OLD_INSTALLATION", false, null));
                    return;
                }
                Instant pause = current.get().pauseUntil(clock.instant());
                if (pause != null) {
                    queue.defer(job, pause);
                    return;
                }
                reading = new Reading(reading.snapshot(), order.refunds(refund.currencyCode()));
            }
        } catch (CashbackOrderSource.Unavailable ex) {
            queue.finish(job, null, ex.failure());
            return;
        }
        // Baixa do resgate (etapa 2b): associa pedido↔reserva pelo cupom em order/paid,
        // cancelamento/void e pagamento tardio. Falha transitória reprocessa o job inteiro.
        if (checkoutSettlement != null) {
            try {
                checkoutSettlement.onOrder(job.store(), job.order());
            } catch (CashbackCheckoutSettlementService.Unavailable | org.springframework.dao.DataAccessException ex) {
                queue.finish(job, null, new Failure("REDEMPTION_SETTLEMENT_UNAVAILABLE", true, null));
                return;
            }
        }
        if (creditsEnabled) {
            queue.finish(job, reading.snapshot(), null, reading.credit());
        } else {
            queue.finish(job, reading.snapshot(), null);
        }
    }

}
