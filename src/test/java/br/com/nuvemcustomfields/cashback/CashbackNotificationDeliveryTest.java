package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackNotificationDelivery.Transport;
import br.com.nuvemcustomfields.cashback.CashbackNotificationDelivery.TransportResult;
import br.com.nuvemcustomfields.cashback.CashbackNotificationEmails.Market;
import br.com.nuvemcustomfields.cashback.CashbackNotificationEmails.Message;
import br.com.nuvemcustomfields.cashback.CashbackNotificationEmails.Prepared;
import br.com.nuvemcustomfields.cashback.CashbackNotificationQueue.Job;
import br.com.nuvemcustomfields.cashback.CashbackNotificationQueue.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;

class CashbackNotificationDeliveryTest {
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final Installation SCOPE = new Installation("721", 81L, 3L);
    private static final Locale LOCALE = Locale.of("es", "MX");
    private static final Job DUE = new Job(17L, SCOPE, 101L, Trigger.EXPIRING, 0);
    private static final Job CLAIM = new Job(17L, SCOPE, 101L, Trigger.EXPIRING, 1);
    private static final Message MESSAGE = new Message("Buyer@example.test", "Cashback", "Saldo vigente");

    private final CashbackNotificationQueue queue = mock(CashbackNotificationQueue.class);
    private final CashbackNotificationEmails emails = mock(CashbackNotificationEmails.class);
    private final Transport transport = mock(Transport.class);
    private final MeterRegistry metrics = new SimpleMeterRegistry();
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CashbackNotificationDelivery delivery = new CashbackNotificationDelivery(queue, emails,
            new TransactionTemplate(manager), transport, Map.of("MX", "mx@example.test", "BR", "br@example.test"),
            metrics, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void schedulesThreeTriggersAndUsesTheExactMarketBeforeRecordingAcceptance() {
        pendingDispatch();
        when(transport.submit(CLAIM.id(), "mx@example.test", MESSAGE)).thenReturn(TransportResult.ACCEPTED);

        delivery.tick();

        for (var trigger : Trigger.values()) {
            verify(queue).schedule(trigger, NOW);
        }
        var steps = inOrder(queue, emails, transport);
        steps.verify(queue).claim(DUE, NOW);
        steps.verify(emails).verifiedMarket(SCOPE);
        steps.verify(queue).lockActiveCredit(CLAIM);
        steps.verify(queue).lockClaim(CLAIM, NOW, false);
        steps.verify(emails).prepareForMarket(SCOPE, CLAIM.order(), CLAIM.trigger(), NOW, LOCALE);
        steps.verify(queue).suppressed("buyer@example.test");
        steps.verify(transport).submit(CLAIM.id(), "mx@example.test", MESSAGE);
        steps.verify(queue).finish(CLAIM, Outcome.ACCEPTED, NOW);
        assertMetric("accepted");
    }

    @Test
    void skipsSuppressedAddressEvenWhenItUsesDifferentCase() {
        pendingDispatch();
        when(queue.suppressed("buyer@example.test")).thenReturn(true);

        delivery.tick();

        verifyNoInteractions(transport);
        verify(queue).finish(CLAIM, Outcome.SUPPRESSED, NOW);
        assertMetric("suppressed");
    }

    @Test
    void skipsCreditThatWasReversedExpiredOrDisabledAfterScheduling() {
        pendingDispatch();
        when(emails.prepareForMarket(SCOPE, CLAIM.order(), CLAIM.trigger(), NOW, LOCALE)).thenReturn(Optional.empty());

        delivery.tick();

        verifyNoInteractions(transport);
        verify(queue).finish(CLAIM, Outcome.INELIGIBLE, NOW);
    }

    @Test
    void skipsAClaimWhoseCreditExpiresBetweenPreparationAndSubmission() {
        pendingDispatch();
        when(emails.prepareForMarket(SCOPE, CLAIM.order(), CLAIM.trigger(), NOW, LOCALE))
                .thenReturn(Optional.of(new Prepared(MESSAGE, NOW)));

        delivery.tick();

        verify(queue).suppressed("buyer@example.test");
        verifyNoInteractions(transport);
        verify(queue).finish(CLAIM, Outcome.INELIGIBLE, NOW);
    }

    @Test
    void skipsRevokedGenerationEvenIfItsMarketWasAlreadyVerified() {
        pendingDispatch();
        when(queue.lockActiveCredit(CLAIM)).thenReturn(false);

        delivery.tick();

        verify(emails, never()).prepareForMarket(SCOPE, CLAIM.order(), CLAIM.trigger(), NOW, LOCALE);
        verifyNoInteractions(transport);
        verify(queue).finish(CLAIM, Outcome.INELIGIBLE, NOW);
    }

    @Test
    void missingSenderFailsClosedWithoutBorrowingOneFromAnotherMarket() {
        pendingDispatch();
        when(emails.verifiedMarket(SCOPE)).thenReturn(Optional.of(new Market("AR", Locale.of("es", "AR"))));

        delivery.tick();

        verifyNoInteractions(transport);
        verify(queue).finish(CLAIM, Outcome.FAILED, NOW);
    }

    @Test
    void retriesAConfirmedRejectionButNeverAnUncertainTransportOutcome() {
        pendingDispatch();
        when(transport.submit(CLAIM.id(), "mx@example.test", MESSAGE))
                .thenReturn(TransportResult.TEMPORARY_REJECTION)
                .thenThrow(new IllegalStateException("connection lost after submission"));

        delivery.tick();
        delivery.tick();

        verify(queue).finish(CLAIM, Outcome.RETRYABLE, NOW);
        verify(queue).finish(CLAIM, Outcome.UNCERTAIN, NOW);
        assertMetric("retryable");
        assertMetric("uncertain");
    }

    @Test
    void retriesProfileFailureBeforeAnyTransportCall() {
        pendingDispatch();
        when(emails.verifiedMarket(SCOPE)).thenThrow(new ResourceAccessException("profile offline"));

        delivery.tick();

        verifyNoInteractions(transport);
        verify(queue).finish(CLAIM, Outcome.RETRYABLE, NOW);
    }

    @Test
    void concurrentWorkerThatLosesTheClaimCannotPrepareOrSend() {
        when(queue.due("READY", NOW)).thenReturn(List.of(DUE));
        when(queue.claim(DUE, NOW)).thenReturn(Optional.empty());

        delivery.tick();

        verifyNoInteractions(emails, transport);
    }

    @Test
    void abandonedAttemptClosesAsUncertainWithoutResending() {
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(queue.due("RUNNING", NOW)).thenReturn(List.of(CLAIM));
        when(queue.lockClaim(CLAIM, NOW, true)).thenReturn(true);

        delivery.tick();

        verify(queue).finish(CLAIM, Outcome.UNCERTAIN, NOW);
        verifyNoInteractions(emails, transport);
        assertMetric("uncertain");
    }

    @Test
    void schedulerRequiresFlagsAndAnExplicitTransport() {
        var context = new ApplicationContextRunner()
                .withUserConfiguration(CashbackNotificationDeliveryConfiguration.class)
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(CashbackOAuth.class, () -> mock(CashbackOAuth.class))
                .withBean(CashbackNotificationEmails.class, () -> emails)
                .withBean(PlatformTransactionManager.class, () -> manager)
                .withBean(MeterRegistry.class, () -> metrics)
                .withPropertyValues("cashback.oauth.enabled=true",
                        "cashback.notifications.senders[MX]=mx@example.test");
        var withTransport = context.withBean(Transport.class, () -> transport);
        withTransport.run(app -> assertThat(app).doesNotHaveBean(CashbackNotificationDelivery.class));
        var enabled = new String[]{"cashback.notifications.enabled=true", "cashback.notifications.suppression-ready=true"};
        context.withPropertyValues(enabled)
                .run(app -> assertThat(app).doesNotHaveBean(CashbackNotificationDelivery.class));
        withTransport.withPropertyValues(enabled)
                .run(app -> assertThat(app).hasSingleBean(CashbackNotificationDelivery.class));
    }

    private void pendingDispatch() {
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(queue.due("READY", NOW)).thenReturn(List.of(DUE));
        when(queue.claim(DUE, NOW)).thenReturn(Optional.of(CLAIM));
        when(queue.lockActiveCredit(CLAIM)).thenReturn(true);
        when(queue.lockClaim(CLAIM, NOW, false)).thenReturn(true);
        when(emails.verifiedMarket(SCOPE)).thenReturn(Optional.of(new Market("MX", LOCALE)));
        when(emails.prepareForMarket(SCOPE, CLAIM.order(), CLAIM.trigger(), NOW, LOCALE))
                .thenReturn(Optional.of(new Prepared(MESSAGE, NOW.plusSeconds(30))));
    }

    private void assertMetric(String outcome) {
        assertThat(metrics.get("cashback.notification.attempts")
                .tags("trigger", "EXPIRING", "outcome", outcome).counter().count()).isEqualTo(1);
    }
}
