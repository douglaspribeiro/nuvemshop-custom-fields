package br.com.nuvemcustomfields.cashback;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackOrderSource.OrderSession;
import br.com.nuvemcustomfields.cashback.CashbackOrderSource.Reading;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CashbackOrderWorkerSourceTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Claim JOB = new Claim(7, 991, 2, 81, 1, 1, "lease");
    private static final Snapshot PAID = new Snapshot(NOW.minusSeconds(600), "open", "paid",
            NOW.minusSeconds(900));
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final CashbackOrderQueue queue = mock(CashbackOrderQueue.class);
    private final CashbackOrderSource source = mock(CashbackOrderSource.class);
    private final OrderSession session = mock(OrderSession.class);
    private final CashbackOrderWorker worker = new CashbackOrderWorker(queue, source, CLOCK, true);

    @Test
    void readsOnlyThroughTheInjectedPlatformSourceWithTheProtectedCredential() {
        when(queue.claim()).thenReturn(Optional.of(JOB));
        when(queue.credential(JOB)).thenReturn(Optional.of(new Credential("protected-credential",
                "read_orders,read_customers", NOW)));
        when(source.open(JOB, "protected-credential")).thenReturn(session);
        when(session.read(true, true)).thenReturn(new Reading(PAID, Review.CREDIT_DISCOUNT_UNATTRIBUTED));

        worker.processNext();

        verify(source).open(JOB, "protected-credential");
        verify(session).read(true, true);
        verify(session, never()).refunds(any());
        verify(queue).finish(JOB, PAID, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);
        verifyNoMoreInteractions(source);
    }

    @Test
    void mapsAnUnavailableSourceFailureWithoutLeakingItsCause() {
        when(queue.claim()).thenReturn(Optional.of(JOB));
        when(queue.credential(JOB)).thenReturn(Optional.of(new Credential("protected",
                "read_orders,read_customers", NOW)));
        when(source.open(JOB, "protected")).thenReturn(session);
        var failure = new Failure("ORDER_REJECTED", false, null);
        when(session.read(true, true)).thenThrow(
                new CashbackOrderSource.Unavailable(failure, new IllegalStateException("private")));

        worker.processNext();

        verify(queue).finish(JOB, null, failure);
        verify(session, never()).refunds(any());
    }

    @Test
    void refusesACredentialThePlatformCannotDecrypt() {
        when(queue.claim()).thenReturn(Optional.of(JOB));
        when(queue.credential(JOB)).thenReturn(Optional.of(new Credential("protected",
                "read_orders,read_customers", NOW)));
        when(source.open(JOB, "protected")).thenThrow(new IllegalStateException("private"));

        worker.processNext();

        verify(queue).finish(JOB, null, new Failure("TOKEN_UNAVAILABLE", false, null));
        verify(source).open(JOB, "protected");
        verifyNoMoreInteractions(source);
    }

    @Test
    void readsRefundHistoryOnlyFromTheSameSessionAndChecksTheInstallationFirst() {
        var refunded = new Snapshot(NOW.minusSeconds(120), "open", "partially_refunded", NOW.minusSeconds(900));
        var history = new CashbackRefundEvidence("BRL", List.of(
                new CashbackRefundEvidence.Entry("PAID", "-4000", NOW.minusSeconds(180))));
        when(queue.claim()).thenReturn(Optional.of(JOB));
        when(queue.credential(JOB)).thenReturn(
                Optional.of(new Credential("protected", "read_orders", NOW)),
                Optional.of(new Credential("protected", "read_orders", NOW)));
        when(source.open(JOB, "protected")).thenReturn(session);
        when(session.read(true, false)).thenReturn(new Reading(refunded,
                new CashbackRefundEvidence("BRL", List.of())));
        when(session.refunds("BRL")).thenReturn(history);

        worker.processNext();

        verify(session).read(true, false);
        verify(session).refunds("BRL");
        verify(queue).finish(JOB, refunded, null, history);
    }
}
