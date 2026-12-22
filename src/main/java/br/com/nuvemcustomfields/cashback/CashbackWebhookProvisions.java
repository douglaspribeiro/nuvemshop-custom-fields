package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.ReplayReason;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class CashbackWebhookProvisions {
    private final JdbcTemplate db;
    private final Clock clock;
    private final String app;

    CashbackWebhookProvisions(JdbcTemplate db, Clock clock, String app) {
        this.db = db;
        this.clock = clock;
        this.app = app;
    }

    @Transactional(timeout = 3)
    public Optional<Provision> claim() {
        Instant now = clock.instant();
        Timestamp time = Timestamp.from(now);
        var next = db.query("""
                SELECT p.store_id, p.generation, p.callback_url, p.attempts
                FROM cashback_webhook_provisions p
                WHERE p.client_id = ? AND ((p.state = 'PENDING' AND p.next_attempt <= ?)
                    OR (p.state = 'RUNNING' AND p.claim_until <= ?))
                  AND EXISTS (
                    SELECT 1 FROM cashback_installations i WHERE i.client_id = p.client_id
                      AND i.store_id = p.store_id AND i.generation = p.generation
                      AND i.revoked_at IS NULL AND (i.orders_retry_after IS NULL OR i.orders_retry_after <= ?)
                  )
                ORDER BY p.next_attempt, p.store_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Provision(row.getLong("store_id"), row.getLong("generation"),
                        row.getString("callback_url"), row.getInt("attempts") + 1, UUID.randomUUID().toString()),
                app, time, time, time).stream().findFirst();
        if (next.isEmpty()) {
            return next;
        }
        var work = next.get();
        if (work.attempt() > CashbackOrderQueue.MAX_ATTEMPTS) {
            db.update("""
                    UPDATE cashback_webhook_provisions SET state = 'FAILED', last_error = 'LEASE_EXPIRED',
                        claim_token = NULL, claim_until = NULL
                    WHERE client_id = ? AND store_id = ? AND generation = ?
                    """, app, work.store(), work.generation());
            return Optional.empty();
        }
        db.update("""
                UPDATE cashback_webhook_provisions
                SET state = 'RUNNING', attempts = ?, claim_token = ?, claim_until = ?
                WHERE client_id = ? AND store_id = ? AND generation = ?
                """, work.attempt(), work.lease(), Timestamp.from(now.plusSeconds(180)),
                app, work.store(), work.generation());
        return next;
    }

    Optional<Credential> credential(Provision work) {
        return db.query("""
                SELECT i.token_ciphertext, i.scopes, i.orders_retry_after FROM cashback_installations i
                JOIN cashback_webhook_provisions p ON i.client_id = p.client_id AND i.store_id = p.store_id
                    AND i.generation = p.generation
                WHERE i.client_id = ? AND i.store_id = ? AND i.generation = ? AND i.revoked_at IS NULL
                    AND p.state = 'RUNNING' AND p.claim_token = ? AND p.claim_until > ?
                """, (row, index) -> CashbackOrderQueue.readCredential(row),
                app, work.store(), work.generation(), work.lease(), Timestamp.from(clock.instant())).stream().findFirst();
    }

    void defer(Provision work, Instant resume) {
        db.update("""
                UPDATE cashback_webhook_provisions
                SET state = 'PENDING', next_attempt = ?, attempts = attempts - 1,
                    claim_token = NULL, claim_until = NULL
                WHERE client_id = ? AND store_id = ? AND generation = ?
                    AND state = 'RUNNING' AND claim_token = ? AND claim_until > ?
                """, Timestamp.from(resume), app, work.store(), work.generation(), work.lease(),
                Timestamp.from(clock.instant()));
    }

    List<String> previousRoutes(Provision work) {
        return db.queryForList("""
                SELECT callback_url FROM cashback_webhook_provisions
                WHERE client_id = ? AND store_id = ? AND generation < ?
                """, String.class, app, work.store(), work.generation());
    }

    @Transactional(timeout = 3)
    public void finish(Provision work, Failure failure) {
        Instant now = clock.instant();
        if (!currentInstallation(work.store(), work.generation())) {
            return;
        }
        boolean retry = failure != null && failure.retryable() && work.attempt() < CashbackOrderQueue.MAX_ATTEMPTS;
        String state = failure == null ? "READY" : retry ? "PENDING" : "FAILED";
        Instant due = failure == null ? now : CashbackOrderQueue.retryAt(now, work.attempt(), failure.providerDelay());
        int changed = db.update("""
                UPDATE cashback_webhook_provisions
                SET state = ?, next_attempt = ?, last_error = ?, claim_token = NULL, claim_until = NULL
                WHERE client_id = ? AND store_id = ? AND generation = ?
                  AND state = 'RUNNING' AND claim_token = ? AND claim_until > ?
                """, state, Timestamp.from(due), failure == null ? null : failure.reason(), app,
                work.store(), work.generation(), work.lease(), Timestamp.from(now));
        if (changed == 1 && failure != null && "RATE_LIMIT".equals(failure.reason())) {
            var resume = Timestamp.from(due);
            db.update("""
                    UPDATE cashback_installations
                    SET orders_retry_after = GREATEST(COALESCE(orders_retry_after, ?), ?)
                    WHERE client_id = ? AND store_id = ? AND generation = ?
                    """, resume, resume, app, work.store(), work.generation());
        }
    }

    Optional<Progress> progress(long store, long generation) {
        return db.query("""
                SELECT state, attempts, last_error FROM cashback_webhook_provisions
                WHERE client_id = ? AND store_id = ? AND generation = ?
                """, (row, index) -> new Progress(row.getString("state"), row.getInt("attempts"),
                        row.getString("last_error")), app, store, generation).stream().findFirst();
    }

    @Transactional(timeout = 3)
    public boolean replay(long store, long generation, String actor, ReplayReason reason) {
        if (!currentInstallation(store, generation)) {
            return false;
        }
        var failed = db.query("""
                SELECT state, attempts, last_error FROM cashback_webhook_provisions
                WHERE client_id = ? AND store_id = ? AND generation = ? AND state = 'FAILED' FOR UPDATE
                """, (row, index) -> new Progress(row.getString("state"), row.getInt("attempts"),
                        row.getString("last_error")), app, store, generation).stream().findFirst();
        if (failed.isEmpty()) {
            return false;
        }
        var now = Timestamp.from(clock.instant());
        db.update("""
                INSERT INTO cashback_webhook_provision_replays
                    (client_id, store_id, generation, actor, reason, requested_at, previous_attempts, previous_error)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, app, store, generation, actor, reason.name(), now, failed.get().attempts(), failed.get().lastError());
        db.update("""
                UPDATE cashback_webhook_provisions
                SET state = 'PENDING', attempts = 0, next_attempt = ?, last_error = NULL
                WHERE client_id = ? AND store_id = ? AND generation = ?
                """, now, app, store, generation);
        return true;
    }

    private boolean currentInstallation(long store, long generation) {
        return !db.query("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL FOR UPDATE
                """, (row, index) -> row.getLong(1), app, store, generation).isEmpty();
    }

    record Provision(long store, long generation, String callback, int attempt, String lease) {}
    record Progress(String state, int attempts, String lastError) {}
}
