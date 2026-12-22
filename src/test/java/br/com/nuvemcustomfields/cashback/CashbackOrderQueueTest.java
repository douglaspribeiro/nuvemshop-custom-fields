package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.ReplayReason;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CashbackOrderQueueTest {
    private static final String APP = "721";
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Timestamp TIME = Timestamp.from(NOW);
    private static final UUID ROUTE = UUID.fromString("96836bf5-78a2-41b7-a84f-506a343d2347");
    private static final Claim JOB = new Claim(7, 991, 2, 81, 1, 1, "lease");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackOrderQueue queue = new CashbackOrderQueue(db, Clock.fixed(NOW, ZoneOffset.UTC), APP);

    @Test
    void routesPaidAndUpdatedSignalsToOneScopedOrderAndStoresBothReceiptTypes() {
        when(db.query(contains("webhook_route = ?"), anyMapper(), eq(APP), eq(991L), eq(ROUTE.toString())))
                .thenReturn(List.of(2L));

        assertThat(queue.accept(ROUTE, 991, 81, "order/paid")).isTrue();
        assertThat(queue.accept(ROUTE, 991, 81, "order/updated")).isTrue();
        assertThat(queue.accept(ROUTE, 991, 81, "order/updated")).isTrue();
        assertThat(queue.accept(ROUTE, 992, 81, "order/updated")).isFalse();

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
        assertThat(new CashbackOrderQueue(db, Clock.fixed(NOW, ZoneOffset.UTC), "722").credential(JOB)).isEmpty();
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
