package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

final class CashbackNotificationQueue {
    static final Duration EXPIRY_NOTICE = Duration.ofHours(24);
    private static final Duration CLAIM_TIMEOUT = Duration.ofMinutes(5);
    private static final int BATCH = 25;
    static final int MAX_ATTEMPTS = 4;

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final String app;

    CashbackNotificationQueue(JdbcTemplate db, TransactionTemplate transactions, String app) {
        this.db = db;
        this.transactions = transactions;
        this.app = app;
    }

    void schedule(Trigger trigger, Instant at) {
        var now = utc(at);
        // The window uses UTC. The final check uses the actual time at dispatch.
        String window = switch (trigger) {
            case PENDING -> "c.available_at > ?";
            case AVAILABLE -> "c.available_at <= ?";
            case EXPIRING -> "c.expires_at <= ?";
        };
        var boundary = trigger == Trigger.EXPIRING ? utc(at.plus(EXPIRY_NOTICE)) : now;
        var credits = db.query("""
                SELECT c.store_id, c.generation, c.order_id
                FROM cashback_credits c
                JOIN cashback_installations i ON i.client_id = c.client_id AND i.store_id = c.store_id
                    AND i.generation = c.generation AND i.revoked_at IS NULL
                WHERE c.client_id = ? AND c.state = ? AND c.expires_at > ? AND %s
                    AND c.remaining_amount > 0 AND c.customer_email IS NOT NULL
                    AND EXISTS (
                        SELECT 1 FROM cashback_notification_preferences p
                        WHERE p.client_id = c.client_id AND p.store_id = c.store_id
                            AND p.generation = c.generation AND p.event_type = ? AND p.selected = TRUE
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM cashback_notification_events e
                        WHERE e.client_id = c.client_id AND e.store_id = c.store_id
                            AND e.order_id = c.order_id AND e.trigger_type = ?
                    )
                ORDER BY c.expires_at, c.store_id, c.order_id
                LIMIT ?
                """.formatted(window), (row, index) -> new Candidate(
                row.getLong("store_id"), row.getLong("generation"), row.getLong("order_id")),
                app, trigger == Trigger.PENDING ? "PENDING" : "AVAILABLE", now, boundary,
                trigger.name(), trigger.name(), BATCH);
        for (var credit : credits) {
            db.update("""
                    INSERT INTO cashback_notification_events
                        (client_id, store_id, generation, order_id, trigger_type, state, next_at, created_at)
                    VALUES (?, ?, ?, ?, ?, 'READY', ?, ?)
                    ON DUPLICATE KEY UPDATE id = cashback_notification_events.id
                    """, app, credit.store(), credit.generation(), credit.order(), trigger.name(), now, now);
        }
    }

    List<Job> due(String state, Instant at) {
        return db.query("""
                SELECT id, store_id, generation, order_id, trigger_type, attempt_count
                FROM cashback_notification_events
                WHERE client_id = ? AND state = ? AND next_at <= ?
                ORDER BY next_at, id LIMIT ?
                """, (row, index) -> new Job(row.getLong("id"), new Installation(app, row.getLong("store_id"),
                row.getLong("generation")), row.getLong("order_id"), Trigger.valueOf(row.getString("trigger_type")),
                row.getInt("attempt_count")), app, state, utc(at), BATCH);
    }

    Optional<Job> claim(Job due, Instant at) {
        return transactions.execute(status -> {
            int changed = db.update("""
                    UPDATE cashback_notification_events
                    SET state = 'RUNNING', next_at = ?, attempt_count = attempt_count + 1
                    WHERE id = ? AND client_id = ? AND state = 'READY' AND attempt_count = ? AND next_at <= ?
                    """, utc(at.plus(CLAIM_TIMEOUT)), due.id(), app, due.attempt(), utc(at));
            if (changed != 1) {
                return Optional.empty();
            }
            var job = new Job(due.id(), due.scope(), due.order(), due.trigger(), due.attempt() + 1);
            db.update("""
                    INSERT INTO cashback_notification_attempts (event_id, attempt_no, started_at)
                    VALUES (?, ?, ?)
                    """, job.id(), job.attempt(), utc(at));
            return Optional.of(job);
        });
    }

    // Installation -> credit -> event is the lock order used for the final eligibility check.
    boolean lockActiveCredit(Job job) {
        var scope = job.scope();
        return !db.queryForList("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL FOR UPDATE
                """, Long.class, app, scope.storeId(), scope.generation()).isEmpty()
                && !db.queryForList("""
                SELECT order_id FROM cashback_credits
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ? FOR UPDATE
                """, Long.class, app, scope.storeId(), scope.generation(), job.order()).isEmpty();
    }

    boolean lockClaim(Job job, Instant at, boolean expired) {
        var comparison = expired ? "<=" : ">";
        return !db.queryForList("""
                SELECT id FROM cashback_notification_events
                WHERE id = ? AND client_id = ? AND state = 'RUNNING' AND attempt_count = ?
                    AND next_at %s ? FOR UPDATE
                """.formatted(comparison), Long.class, job.id(), app, job.attempt(), utc(at)).isEmpty();
    }

    boolean suppressed(String email) {
        return !db.queryForList("""
                SELECT recipient FROM cashback_notification_suppressions WHERE recipient = ? FOR UPDATE
                """, String.class, email).isEmpty();
    }

    void finish(Job job, Outcome outcome, Instant at) {
        boolean retry = outcome == Outcome.RETRYABLE && job.attempt() < MAX_ATTEMPTS;
        boolean exhausted = outcome == Outcome.RETRYABLE && !retry;
        var next = retry ? utc(at.plus(Duration.ofMinutes(1L << (job.attempt() - 1)))) : utc(at);
        String state = retry ? "READY" : exhausted ? "FAILED" : outcome.name();
        db.update("""
                UPDATE cashback_notification_attempts SET outcome = ?, finished_at = ?
                WHERE event_id = ? AND attempt_no = ?
                """, exhausted ? "RETRY_EXHAUSTED" : outcome.name(), utc(at), job.id(), job.attempt());
        db.update("""
                UPDATE cashback_notification_events SET state = ?, next_at = ?, finished_at = ?
                WHERE id = ? AND client_id = ?
                """, state, next, retry ? null : utc(at), job.id(), app);
    }

    private static LocalDateTime utc(Instant time) {
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    enum Outcome { ACCEPTED, SUPPRESSED, INELIGIBLE, RETRYABLE, FAILED, UNCERTAIN }

    record Job(long id, Installation scope, long order, Trigger trigger, int attempt) {}

    private record Candidate(long store, long generation, long order) {}
}
