package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackNotificationEmails.Market;
import br.com.nuvemcustomfields.cashback.CashbackNotificationQueue.Job;
import br.com.nuvemcustomfields.cashback.CashbackNotificationQueue.Outcome;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

final class CashbackNotificationDelivery {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackNotificationDelivery.class);

    private final CashbackNotificationQueue queue;
    private final CashbackNotificationEmails emails;
    private final TransactionTemplate transactions;
    private final Transport transport;
    private final Map<String, String> senders;
    private final MeterRegistry metrics;
    private final Clock clock;

    CashbackNotificationDelivery(CashbackNotificationQueue queue, CashbackNotificationEmails emails,
            TransactionTemplate transactions, Transport transport, Map<String, String> senders,
            MeterRegistry metrics, Clock clock) {
        if (senders.isEmpty() || senders.entrySet().stream().anyMatch(entry ->
                !entry.getKey().matches("[A-Z]{2}") || !CashbackNotificationEmails.isMailbox(entry.getValue()))) {
            throw new IllegalArgumentException("Remetentes Cashback inválidos");
        }
        this.queue = queue;
        this.emails = emails;
        this.transactions = transactions;
        this.transport = transport;
        this.senders = Map.copyOf(senders);
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${cashback.notifications.poll-ms:60000}")
    void tick() {
        for (var job : queue.due("RUNNING", clock.instant())) {
            runSafely(job, () -> reconcileAbandoned(job));
        }
        for (var trigger : Trigger.values()) {
            queue.schedule(trigger, clock.instant());
        }
        for (var due : queue.due("READY", clock.instant())) {
            runSafely(due, () -> queue.claim(due, clock.instant()).ifPresent(this::process));
        }
    }

    private void runSafely(Job job, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            // An uncleared claim may have reached the transport. Reconciliation closes it without resending.
            LOG.warn("cashback.notification_processing_failed event_id={} error_type={}", job.id(),
                    failure.getClass().getSimpleName());
        }
    }

    private void reconcileAbandoned(Job job) {
        var result = transactions.execute(status -> {
            var now = clock.instant();
            if (!queue.lockClaim(job, now, true)) {
                return null;
            }
            queue.finish(job, Outcome.UNCERTAIN, now);
            return Outcome.UNCERTAIN;
        });
        count(job, result);
    }

    private void process(Job job) {
        Optional<Market> market = Optional.empty();
        boolean profileFailed = false;
        try {
            market = emails.verifiedMarket(job.scope());
        } catch (RestClientException temporary) {
            profileFailed = true;
        }
        dispatch(job, market, profileFailed);
    }

    private void dispatch(Job job, Optional<Market> market, boolean profileFailed) {
        var result = transactions.execute(status -> {
            boolean active = queue.lockActiveCredit(job);
            if (!queue.lockClaim(job, clock.instant(), false)) {
                return null;
            }
            Outcome outcome = Outcome.INELIGIBLE;
            if (active) {
                outcome = profileFailed ? Outcome.RETRYABLE
                        : market.map(value -> send(job, value)).orElse(Outcome.INELIGIBLE);
            }
            queue.finish(job, outcome, clock.instant());
            return outcome;
        });
        count(job, result);
    }

    private Outcome send(Job job, Market market) {
        String from = senders.get(market.country());
        if (from == null) {
            return Outcome.FAILED;
        }
        var message = emails.prepareForMarket(job.scope(), job.order(), job.trigger(), clock.instant(), market.locale());
        if (message.isEmpty()) {
            return Outcome.INELIGIBLE;
        }
        var prepared = message.get();
        var email = prepared.message();
        if (queue.suppressed(email.recipient().toLowerCase(Locale.ROOT))) {
            return Outcome.SUPPRESSED;
        }
        if (!clock.instant().isBefore(prepared.validUntil())) {
            return Outcome.INELIGIBLE;
        }
        try {
            return switch (transport.submit(job.id(), from, email)) {
                case ACCEPTED -> Outcome.ACCEPTED;
                case TEMPORARY_REJECTION -> Outcome.RETRYABLE;
                case PERMANENT_REJECTION -> Outcome.FAILED;
                case UNKNOWN -> Outcome.UNCERTAIN;
            };
        } catch (RuntimeException unknown) {
            return Outcome.UNCERTAIN;
        }
    }

    private void count(Job job, Outcome outcome) {
        if (outcome == null) {
            return;
        }
        var label = outcome == Outcome.RETRYABLE && job.attempt() >= CashbackNotificationQueue.MAX_ATTEMPTS
                ? "retry_exhausted" : outcome.name().toLowerCase(Locale.ROOT);
        metrics.counter("cashback.notification.attempts", "trigger", job.trigger().name(), "outcome", label).increment();
    }

    interface Transport {
        // Bounded call. A temporary rejection must prove the provider did not accept the message.
        TransportResult submit(long eventId, String from, CashbackNotificationEmails.Message email);
    }

    enum TransportResult { ACCEPTED, TEMPORARY_REJECTION, PERMANENT_REJECTION, UNKNOWN }
}
