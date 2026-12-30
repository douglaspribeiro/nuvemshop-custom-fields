package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.ReplayReason;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CashbackOrderQueueTest {
    private static final String APP = "721";
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Timestamp TIME = Timestamp.from(NOW);
    private static final UUID ROUTE = UUID.fromString("96836bf5-78a2-41b7-a84f-506a343d2347");
    private static final Claim JOB = new Claim(7, 991, 2, 81, 1, 1, "lease");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackLedger ledger = mock(CashbackLedger.class);
    private final CashbackOrderQueue queue = new CashbackOrderQueue(db, Clock.fixed(NOW, ZoneOffset.UTC), APP, ledger);

    @Test
    void routesPaidAndUpdatedSignalsToOneScopedOrderAndStoresBothReceiptTypes() {
        when(db.query(contains("webhook_route = ?"), anyMapper(), eq(APP), eq(991L), eq(ROUTE.toString())))
                .thenReturn(List.of(2L));

        assertThat(queue.accept(ROUTE, signal(991, 81, "order/paid"))).isTrue();
        assertThat(queue.accept(ROUTE, signal(991, 81, "order/updated"))).isTrue();
        assertThat(queue.accept(ROUTE, signal(991, 81, "order/updated"))).isTrue();
        assertThat(queue.accept(ROUTE, signal(992, 81, "order/updated"))).isFalse();

        var writes = inOrder(db);
        writes.verify(db).update(contains("signal_count = signal_count + 1"), eq(APP), eq(991L), eq(2L),
                eq(81L), eq(TIME), eq(TIME));
        writes.verify(db).update(contains("received_count = received_count + 1"), eq("order/paid"), eq(TIME),
                eq(TIME), eq(APP), eq(991L), eq(2L), eq(81L), eq(TIME));
        verify(db, times(2)).update(contains("INSERT INTO cashback_order_receipts"), eq("order/updated"),
                eq(TIME), eq(TIME), eq(APP), eq(991L), eq(2L), eq(81L), eq(TIME));
        verify(db, times(3)).update(contains("signal_count = signal_count + 1"), eq(APP), eq(991L), eq(2L),
                eq(81L), eq(TIME), eq(TIME));
    }

    @Test
    void readsTheSharedPauseOnlyForTheClaimedAppStoreAndGeneration() throws SQLException {
        Instant resume = NOW.plusSeconds(90);
        var row = mock(ResultSet.class);
        when(row.getString("token_ciphertext")).thenReturn("protected");
        when(row.getString("scopes")).thenReturn("read_orders");
        when(row.getTimestamp("orders_retry_after")).thenReturn(Timestamp.from(resume));
        when(db.query(contains("j.claim_until > ?"), anyMapper(), eq(APP), eq(991L), eq(2L),
                eq(JOB.id()), eq(JOB.token()), eq(TIME)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        assertThat(queue.credential(JOB)).contains(new Credential("protected", "read_orders", resume));
        assertThat(queue.credential(new Claim(7, 991, 1, 81, 1, 1, "old"))).isEmpty();
        assertThat(queue.credential(new Claim(7, 992, 2, 81, 1, 1, "other"))).isEmpty();
        assertThat(queue.credential(new Claim(7, 991, 2, 81, 1, 1, "expired"))).isEmpty();
        assertThat(new CashbackOrderQueue(db, Clock.fixed(NOW, ZoneOffset.UTC), "722", ledger).credential(JOB)).isEmpty();
    }

    @Test
    void deferralReleasesOnlyTheCurrentLeaseWithoutSpendingAnAttempt() {
        Instant resume = NOW.plusSeconds(90);
        queue.defer(JOB, resume);
        verify(db).update(contains("attempts = attempts - 1"), eq(Timestamp.from(resume)), eq(JOB.id()),
                eq(APP), eq(JOB.store()), eq(JOB.generation()), eq(JOB.token()), eq(TIME));
    }

    @Test
    void anOldGenerationOrExpiredLeaseCannotWriteToCurrentOrder() throws Exception {
        lockedJob(1, null);
        queue.finish(JOB, new Snapshot(NOW, "open", "paid", NOW), null);
        verifyState(JOB, "STALE", NOW, "OLD_INSTALLATION", false);
        verify(db, never()).update(contains("SET observed_version"), any(Object[].class));

        var expired = new Claim(7, 991, 2, 81, 1, 2, "expired");
        currentInstallation();
        queue.finish(expired, new Snapshot(NOW, "open", "paid", NOW), null);
        verify(db, never()).update(contains("SET observed_version"), any(Object[].class));
    }

    @Test
    void ignoresOlderAndRepeatedSnapshotsWithoutRegressingPaidState() throws Exception {
        currentInstallation();
        var paid = new Snapshot(NOW.minusSeconds(30), "open", "paid", NOW.minusSeconds(60));
        lockedJob(1, paid);

        queue.finish(JOB, new Snapshot(NOW.minusSeconds(90), "open", "pending", null), null);
        queue.finish(JOB, paid, null);

        verify(db, times(2)).update(contains("SET state = ?, next_attempt"), eq("DONE"), eq(TIME),
                eq(null), eq(true), eq(JOB.id()), eq(APP));
        verify(db, never()).update(contains("SET observed_version"), any(Object[].class));
    }

    @Test
    void writesPaidRevisionOnceAndLeavesLaterSignalsPending() throws Exception {
        currentInstallation();
        lockedJob(2, new Snapshot(NOW.minusSeconds(120), "open", "pending", null));

        queue.finish(JOB, new Snapshot(NOW, "open", "paid", NOW.minusSeconds(60)), null);

        var operations = inOrder(db);
        operations.verify(db).update(contains("SET observed_version"), eq(TIME), eq("open"), eq("paid"),
                eq(Timestamp.from(NOW.minusSeconds(60))), eq(JOB.id()), eq(APP));
        operations.verify(db).update(contains("SET state = ?, next_attempt"), eq("PENDING"),
                eq(TIME), eq(null), eq(true), eq(JOB.id()), eq(APP));
    }

    @Test
    void conflictingStatesAtTheSameRevisionWaitForAStableRead() throws Exception {
        currentInstallation();
        lockedJob(1, new Snapshot(NOW, "open", "paid", NOW));
        queue.finish(JOB, new Snapshot(NOW, "open", "pending", null), null);

        verifyState(JOB, "PENDING", NOW.plusSeconds(10), "VERSION_CONFLICT", false);
        verify(db, never()).update(contains("SET observed_version"), any(Object[].class));
    }

    @Test
    void honorsRateLimitForTheInstallationAndParksExhaustedRetry() throws Exception {
        currentInstallation();
        lockedJob(1, null);
        var last = new Claim(JOB.id(), JOB.store(), JOB.generation(), JOB.order(), 1, 5, JOB.token());

        queue.finish(JOB, null, new Failure("RATE_LIMIT", true, NOW.plusSeconds(120)));
        queue.finish(last, null, new Failure("ORDER_UNAVAILABLE", true, null));

        Timestamp retry = Timestamp.from(NOW.plusSeconds(120));
        verify(db).update(contains("SET orders_retry_after"), eq(retry), eq(retry), eq(APP), eq(991L), eq(2L));
        verifyState(JOB, "PENDING", NOW.plusSeconds(120), "RATE_LIMIT", false);
        verifyState(last, "FAILED", NOW.plusSeconds(160), "ORDER_UNAVAILABLE", false);
    }

    @Test
    void exhaustedWorkerLeaseBecomesVisibleAsFailed() {
        var exhausted = new Claim(JOB.id(), JOB.store(), JOB.generation(), JOB.order(), 1, 6, "random");
        when(db.query(contains("FOR UPDATE SKIP LOCKED"), anyMapper(), eq(APP), eq(TIME), eq(TIME), eq(TIME)))
                .thenReturn(List.of(exhausted));
        assertThat(queue.claim()).isEmpty();
        verifyState(exhausted, "FAILED", NOW, "LEASE_EXPIRED", false);
    }

    @Test
    void replayRequiresCurrentInstallationAndWritesAuditBeforeQueueing() {
        assertThat(queue.replay(991, 1, 7, "operator-account", ReplayReason.OPERATOR_REVIEW)).isFalse();
        currentInstallation();
        when(db.query(contains("AND state = 'FAILED'"), anyMapper(), eq(7L), eq(APP), eq(991L), eq(2L)))
                .thenReturn(Collections.singletonList(new CashbackOrderQueue.FailedJob(7, 0, 5, "RATE_LIMIT")))
                .thenReturn(List.of());
        assertThat(queue.replay(991, 2, 7, "operator-account", ReplayReason.PROVIDER_RECOVERED)).isTrue();
        assertThat(queue.replay(991, 2, 7, "operator-account", ReplayReason.PROVIDER_RECOVERED)).isFalse();
        var order = inOrder(db);
        order.verify(db).update(contains("INSERT INTO cashback_order_replays"), eq(7L), eq("operator-account"),
                eq("PROVIDER_RECOVERED"), eq(TIME), eq(5), eq("RATE_LIMIT"));
        order.verify(db).update(contains("SET state = ?, next_attempt"), eq("PENDING"), eq(TIME), eq(null),
                eq(true), eq(7L), eq(APP));
    }

    @Test
    void writesObservationAndAttemptsCreditBeforeAcknowledgingTheJob() throws SQLException {
        currentInstallation();
        lockedJob(1, null);
        var incoming = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));
        var evidence = mock(CashbackPaidOrder.Merchandise.class);
        when(ledger.grant(JOB, incoming, evidence, NOW)).thenReturn(Optional.empty());

        queue.finish(JOB, incoming, null, evidence);

        var chronology = inOrder(db, ledger);
        chronology.verify(db).query(contains("AND revoked_at IS NULL FOR UPDATE"), anyMapper(),
                eq(APP), eq(991L), eq(2L));
        chronology.verify(db).query(contains("claim_until > ? FOR UPDATE"), anyMapper(), eq(7L), eq(APP), eq(991L),
                eq(2L), eq("lease"), eq(TIME));
        chronology.verify(db).update(contains("SET observed_version"), eq(TIME), eq("open"), eq("paid"),
                eq(Timestamp.from(incoming.paidAt())), eq(JOB.id()), eq(APP));
        chronology.verify(ledger).grant(JOB, incoming, evidence, NOW);
        chronology.verify(db).update(contains("SET state = ?, next_attempt"), eq("DONE"), eq(TIME),
                eq(null), eq(true), eq(JOB.id()), eq(APP));
    }

    @Test
    void parksUnattributedPaidOrdersForTheExistingAuditedReplay() throws SQLException {
        currentInstallation();
        var incoming = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));
        lockedJob(1, incoming);
        when(ledger.grant(JOB, incoming, Review.CREDIT_DISCOUNT_UNATTRIBUTED, NOW))
                .thenReturn(Optional.of(Review.CREDIT_DISCOUNT_UNATTRIBUTED));

        queue.finish(JOB, incoming, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);

        verify(ledger).grant(JOB, incoming, Review.CREDIT_DISCOUNT_UNATTRIBUTED, NOW);
        verifyState(JOB, "FAILED", NOW.plusSeconds(10), "CREDIT_DISCOUNT_UNATTRIBUTED", false);
    }

    @Test
    void obsoleteInstallationsLeasesAndOutOfOrderSnapshotsNeverReachTheLedger() throws SQLException {
        var latest = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));
        var older = new Snapshot(NOW.minusSeconds(5), "open", "paid", NOW.minusSeconds(20));
        lockedJob(1, latest);
        queue.finish(JOB, latest, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);
        currentInstallation();
        queue.finish(JOB, older, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);
        queue.finish(new Claim(7, 991, 2, 81, 1, 1, "expired"), latest, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);
        queue.finish(JOB, new Snapshot(NOW, "closed", "paid", latest.paidAt()), null,
                Review.CREDIT_DISCOUNT_UNATTRIBUTED);

        verifyNoInteractions(ledger);
    }

    @Test
    void waitsForANewerSignalBeforeGrantingOrParkingTheOrder() throws SQLException {
        currentInstallation();
        lockedJob(JOB.signals() + 1, null);
        var incoming = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));

        queue.finish(JOB, incoming, null, Review.CREDIT_DISCOUNT_UNATTRIBUTED);

        verifyNoInteractions(ledger);
        verifyState(JOB, "PENDING", NOW, null, true);
    }

    @Test
    void persistsAnAmbiguousRefundForReconciliationWithoutCallingTheGrantPath() throws SQLException {
        currentInstallation();
        var refunded = new Snapshot(NOW, "cancelled", "refunded", NOW.minusSeconds(30));
        var evidence = new CashbackRefundEvidence("BRL", List.of());
        lockedJob(JOB.signals(), refunded);
        when(ledger.reconcileRefund(JOB, refunded, evidence, NOW)).thenReturn(Optional.of(Review.REFUND_EVIDENCE_INCOMPLETE));

        queue.finish(JOB, refunded, null, evidence);

        verify(ledger).reconcileRefund(JOB, refunded, evidence, NOW);
        verify(ledger, never()).grant(any(), any(), any(), any());
        verifyState(JOB, "FAILED", NOW.plusSeconds(10), "REFUND_EVIDENCE_INCOMPLETE", false);
    }

    @Test
    void queuesAdditionalSignalsForRefundReviewsWithoutReopeningUnrelatedFailures() {
        when(db.query(contains("webhook_route = ?"), anyMapper(), eq(APP), eq(991L), eq(ROUTE.toString())))
                .thenReturn(List.of(2L));

        assertThat(queue.accept(ROUTE, signal(991, 81, "order/updated"))).isTrue();

        verify(db).update(contains("state = 'FAILED' AND last_error IN (\n    'REFUND_EVIDENCE_INCOMPLETE'"),
                eq(APP), eq(991L), eq(2L), eq(81L), eq(TIME), eq(TIME));
    }

    @Test
    void anOlderProviderReadCannotCloseAPaymentStillAwaitingAssessment() throws SQLException {
        currentInstallation();
        var latest = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));
        var older = new Snapshot(NOW.minusSeconds(30), "open", "pending", null);
        lockedJob(JOB.signals(), latest);

        queue.finish(JOB, older, null, null);

        verifyNoInteractions(ledger);
        verifyState(JOB, "PENDING", NOW.plusSeconds(10), "CREDIT_ORDER_REVISION_STALE", false);
    }

    @Test
    void rereadsANewSignalAfterAStaleLastAttemptAndCapsRetriesForThatSignal() throws SQLException {
        currentInstallation();
        var latest = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));
        var older = new Snapshot(NOW.minusSeconds(30), "open", "pending", null);
        long newSignalCount = JOB.signals() + 1;
        lockedJob(newSignalCount, latest);
        var lastOldSignal = new Claim(JOB.id(), JOB.store(), JOB.generation(), JOB.order(), JOB.signals(),
                CashbackOrderQueue.MAX_ATTEMPTS, JOB.token());
        var lastNewSignal = new Claim(JOB.id(), JOB.store(), JOB.generation(), JOB.order(), newSignalCount,
                CashbackOrderQueue.MAX_ATTEMPTS, JOB.token());

        queue.finish(lastOldSignal, older, null, null);
        queue.finish(lastNewSignal, older, null, null);

        verifyState(lastOldSignal, "PENDING", NOW, null, true);
        verifyState(lastNewSignal, "FAILED", NOW.plusSeconds(160), "CREDIT_ORDER_REVISION_STALE", false);
        verify(db, never()).update(contains("SET observed_version"), any(Object[].class));
        verifyNoInteractions(ledger);
    }

    @Test
    void aNewSignalDuringARateLimitedLastAttemptPreservesThePauseAndRetryLimit() throws SQLException {
        currentInstallation();
        lockedJob(JOB.signals() + 1, null);
        var last = new Claim(JOB.id(), JOB.store(), JOB.generation(), JOB.order(), JOB.signals(),
                CashbackOrderQueue.MAX_ATTEMPTS, JOB.token());
        Instant resume = NOW.plusSeconds(200);

        queue.finish(last, null, new Failure("RATE_LIMIT", true, resume));

        var retry = Timestamp.from(resume);
        verify(db).update(contains("SET orders_retry_after"), eq(retry), eq(retry), eq(APP), eq(991L), eq(2L));
        verifyState(last, "FAILED", resume, "RATE_LIMIT", false);
        verifyNoInteractions(ledger);
    }

    @Test
    void failedLedgerWriteDoesNotAcknowledgeTheJob() throws SQLException {
        currentInstallation();
        lockedJob(1, null);
        var incoming = new Snapshot(NOW, "open", "paid", NOW.minusSeconds(20));
        var evidence = mock(CashbackPaidOrder.Merchandise.class);
        when(ledger.grant(JOB, incoming, evidence, NOW))
                .thenThrow(new DataAccessResourceFailureException("mock: failed movement insert"));

        assertThatThrownBy(() -> queue.finish(JOB, incoming, null, evidence))
                .isInstanceOf(DataAccessResourceFailureException.class);
        verify(db, never()).update(contains("SET state = ?, next_attempt"), any(Object[].class));
    }

    @Test
    void refusesOtherPlatformsAppsAndOpaqueReferencesBeforeTouchingTheDatabase() {
        var shopify = new CashbackPlatform.Signal(new CashbackPlatform.Order(new CashbackPlatform.Shop(
                CashbackPlatform.Kind.SHOPIFY, APP, "991"), "81"), "order/paid");
        var otherApp = new CashbackPlatform.Signal(new CashbackPlatform.Order(new CashbackPlatform.Shop(
                CashbackPlatform.Kind.NUVEMSHOP, "722", "991"), "81"), "order/paid");
        var opaqueOrder = new CashbackPlatform.Signal(new CashbackPlatform.Order(new CashbackPlatform.Shop(
                CashbackPlatform.Kind.NUVEMSHOP, APP, "991"), "gid://shopify/Order/81"), "order/paid");

        assertThat(queue.accept(ROUTE, shopify)).isFalse();
        assertThat(queue.accept(ROUTE, otherApp)).isFalse();
        assertThatThrownBy(() -> queue.accept(ROUTE, opaqueOrder)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db);
    }

    @Test
    void keepsTheSameOrderAndRouteInSeparateAppAndStoreScopes() {
        when(db.query(contains("webhook_route = ?"), anyMapper(), eq(APP), eq(991L), eq(ROUTE.toString())))
                .thenReturn(List.of(2L));
        when(db.query(contains("webhook_route = ?"), anyMapper(), eq("722"), eq(991L), eq(ROUTE.toString())))
                .thenReturn(List.of(5L));
        when(db.query(contains("webhook_route = ?"), anyMapper(), eq(APP), eq(992L), eq(ROUTE.toString())))
                .thenReturn(List.of(3L));
        var otherApp = new CashbackOrderQueue(db, Clock.fixed(NOW, ZoneOffset.UTC), "722", ledger);

        assertThat(queue.accept(ROUTE, signal(991, 81, "order/paid"))).isTrue();
        assertThat(otherApp.accept(ROUTE, signal("722", 991, 81, "order/paid"))).isTrue();
        assertThat(queue.accept(ROUTE, signal(992, 81, "order/updated"))).isTrue();

        verify(db).update(contains("INSERT INTO cashback_order_jobs"), eq(APP), eq(991L), eq(2L), eq(81L),
                eq(TIME), eq(TIME));
        verify(db).update(contains("INSERT INTO cashback_order_jobs"), eq("722"), eq(991L), eq(5L), eq(81L),
                eq(TIME), eq(TIME));
        verify(db).update(contains("INSERT INTO cashback_order_jobs"), eq(APP), eq(992L), eq(3L), eq(81L),
                eq(TIME), eq(TIME));
        verify(db).update(contains("INSERT INTO cashback_order_receipts"), eq("order/paid"), eq(TIME), eq(TIME),
                eq(APP), eq(991L), eq(2L), eq(81L), eq(TIME));
        verify(db).update(contains("INSERT INTO cashback_order_receipts"), eq("order/paid"), eq(TIME), eq(TIME),
                eq("722"), eq(991L), eq(5L), eq(81L), eq(TIME));
        verify(db).update(contains("INSERT INTO cashback_order_receipts"), eq("order/updated"), eq(TIME), eq(TIME),
                eq(APP), eq(992L), eq(3L), eq(81L), eq(TIME));
    }

    private static CashbackPlatform.Signal signal(long store, long order, String topic) {
        return signal(APP, store, order, topic);
    }

    private static CashbackPlatform.Signal signal(String app, long store, long order, String topic) {
        return new CashbackPlatform.Signal(new CashbackPlatform.Order(new CashbackPlatform.Shop(
                CashbackPlatform.Kind.NUVEMSHOP, app, Long.toString(store)), Long.toString(order)), topic);
    }

    private void currentInstallation() {
        when(db.query(contains("SELECT scopes FROM cashback_installations"), anyMapper(),
                eq(APP), eq(991L), eq(2L))).thenReturn(List.of(true));
    }

    private void lockedJob(long signals, Snapshot snapshot) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("signal_count")).thenReturn(signals);
        if (snapshot != null) {
            when(row.getTimestamp("observed_version")).thenReturn(Timestamp.from(snapshot.version()));
            when(row.getString("order_status")).thenReturn(snapshot.status());
            when(row.getString("payment_status")).thenReturn(snapshot.paymentStatus());
            if (snapshot.paidAt() != null) {
                when(row.getTimestamp("paid_at")).thenReturn(Timestamp.from(snapshot.paidAt()));
            }
        }
        when(db.query(contains("SELECT signal_count, observed_version"), anyMapper(), eq(7L), eq(APP), eq(991L),
                eq(2L), eq("lease"), eq(TIME))).thenAnswer(call ->
                List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
    }

    private void verifyState(Claim job, String state, Instant due, String reason, boolean reset) {
        verify(db).update(contains("SET state = ?, next_attempt"), eq(state), eq(Timestamp.from(due)),
                eq(reason), eq(reset), eq(job.id()), eq(APP));
    }

    private static RowMapper<Object> anyMapper() {
        return any();
    }
}
