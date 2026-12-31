package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackNotificationQueue.Job;
import br.com.nuvemcustomfields.cashback.CashbackNotificationQueue.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CashbackNotificationQueueTest {
    private static final String APP = "721";
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final LocalDateTime UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private static final Installation SCOPE = new Installation(APP, 81L, 3L);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CashbackNotificationQueue queue =
            new CashbackNotificationQueue(db, new TransactionTemplate(manager), APP);

    @Test
    void appliesDistinctDueWindowsForAllThreeTriggers() {
        queue.schedule(Trigger.PENDING, NOW);
        queue.schedule(Trigger.AVAILABLE, NOW);
        queue.schedule(Trigger.EXPIRING, NOW);

        verify(db).query(contains("c.available_at > ?"), any(RowMapper.class), eq(APP), eq("PENDING"),
                eq(UTC), eq(UTC), eq("PENDING"), eq("PENDING"), eq(25));
        verify(db).query(contains("c.available_at <= ?"), any(RowMapper.class), eq(APP), eq("AVAILABLE"),
                eq(UTC), eq(UTC), eq("AVAILABLE"), eq("AVAILABLE"), eq(25));
        verify(db).query(contains("c.expires_at <= ?"), any(RowMapper.class), eq(APP), eq("AVAILABLE"),
                eq(UTC), eq(UTC.plusHours(24)), eq("EXPIRING"), eq("EXPIRING"), eq(25));
    }

    @Test
    void recordsExactlyOneAttemptBeforeTheWinningClaimCommits() {
        var due = job(0);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(db.update(contains("attempt_count = attempt_count + 1"), eq(UTC.plusMinutes(5)),
                eq(due.id()), eq(APP), eq(0), eq(UTC))).thenReturn(1, 0);

        assertThat(queue.claim(due, NOW)).contains(job(1));
        assertThat(queue.claim(due, NOW)).isEmpty();

        var steps = inOrder(db, manager);
        steps.verify(db).update(contains("INSERT INTO cashback_notification_attempts"), eq(due.id()), eq(1), eq(UTC));
        steps.verify(manager).commit(any());
        verify(db, never()).update(anyString(), eq(due.id()), eq(2), eq(UTC));
    }

    @Test
    void temporaryRejectionBacksOffButTheFourthAttemptIsTerminal() {
        queue.finish(job(1), Outcome.RETRYABLE, NOW);
        queue.finish(job(2), Outcome.RETRYABLE, NOW);
        queue.finish(job(3), Outcome.RETRYABLE, NOW);
        queue.finish(job(4), Outcome.RETRYABLE, NOW);

        verify(db).update(contains("UPDATE cashback_notification_events"), eq("READY"), eq(UTC.plusMinutes(1)),
                isNull(), eq(17L), eq(APP));
        verify(db).update(contains("UPDATE cashback_notification_events"), eq("READY"), eq(UTC.plusMinutes(4)),
                isNull(), eq(17L), eq(APP));

        verify(db).update(contains("UPDATE cashback_notification_attempts"), eq("RETRYABLE"), eq(UTC), eq(17L), eq(2));
        verify(db).update(contains("UPDATE cashback_notification_events"), eq("READY"), eq(UTC.plusMinutes(2)),
                isNull(), eq(17L), eq(APP));
        verify(db).update(contains("UPDATE cashback_notification_attempts"), eq("RETRY_EXHAUSTED"), eq(UTC),
                eq(17L), eq(4));
        verify(db).update(contains("UPDATE cashback_notification_events"), eq("FAILED"), eq(UTC), eq(UTC),
                eq(17L), eq(APP));
    }

    @Test
    void uncertainResultIsPersistedAsTerminal() {
        queue.finish(job(1), Outcome.UNCERTAIN, NOW);

        verify(db).update(contains("UPDATE cashback_notification_events"), eq("UNCERTAIN"), eq(UTC), eq(UTC),
                eq(17L), eq(APP));
    }

    private static Job job(int attempt) {
        return new Job(17L, SCOPE, 101L, Trigger.EXPIRING, attempt);
    }
}
