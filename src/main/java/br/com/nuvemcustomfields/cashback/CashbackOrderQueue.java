package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class CashbackOrderQueue {
    static final int MAX_ATTEMPTS = 5;
    private static final String REOPEN_ON_SIGNAL = """
            state = 'DONE' OR (state = 'FAILED' AND last_error IN (
                'REFUND_EVIDENCE_INCOMPLETE', 'REFUND_ALLOCATION_UNCERTAIN',
                'REFUND_REDEMPTION_REVIEW', 'REFUND_CONSUMED_REVIEW'))
            """.strip();
    private final JdbcTemplate db;
    private final Clock clock;
    private final String app;
    private final CashbackLedger ledger;

    CashbackOrderQueue(JdbcTemplate db, Clock clock, String app, CashbackLedger ledger) {
        this.db = db;
        this.clock = clock;
        this.app = app;
        this.ledger = ledger;
    }

    @Transactional(timeout = 2)
    public boolean accept(UUID route, CashbackPlatform.Signal signal) {
        var orderRef = signal.order();
        var shop = orderRef.shop();
        // V124–V129 represent Nuvemshop only. Resolve other platforms before sharing the ledger.
        if (shop.platform() != CashbackPlatform.Kind.NUVEMSHOP || !app.equals(shop.appId())) {
            return false;
        }
        long store = NuvemshopCashbackOrders.legacyId(shop.externalId());
        long order = NuvemshopCashbackOrders.legacyId(orderRef.externalId());
        var generation = db.query("""
                SELECT generation, scopes FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND webhook_route = ? AND revoked_at IS NULL
                FOR UPDATE
                """, (row, index) -> canReadOrders(row.getString("scopes")) ? row.getLong("generation") : null,
                app, store, route.toString()).stream().filter(Objects::nonNull).findFirst();
        if (generation.isEmpty()) {
            return false;
        }
        var receipt = signal.inGeneration(generation.get());
        var now = Timestamp.from(clock.instant());
        db.update("""
                INSERT INTO cashback_order_jobs (client_id, store_id, generation, order_id, next_attempt)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE signal_count = signal_count + 1,
                    next_attempt = IF(%1$s, ?, next_attempt),
                    attempts = IF(%1$s, 0, attempts),
                    state = IF(%1$s, 'PENDING', state)
                """.formatted(REOPEN_ON_SIGNAL), app, store, receipt.generation(), order, now, now);
        db.update("""
                INSERT INTO cashback_order_receipts (job_id, event, first_received_at, last_received_at)
                SELECT id, ?, ?, ? FROM cashback_order_jobs
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ?
                ON DUPLICATE KEY UPDATE received_count = received_count + 1, last_received_at = ?
                """, receipt.signal().topic(), now, now, app, store, receipt.generation(), order, now);
        return true;
    }

    @Transactional(timeout = 3)
    public Optional<Claim> claim() {
        Instant now = clock.instant();
        var candidate = db.query("""
                SELECT j.id, j.store_id, j.generation, j.order_id, j.signal_count, j.attempts
                FROM cashback_order_jobs j
                WHERE j.client_id = ?
                  AND ((j.state = 'PENDING' AND j.next_attempt <= ?)
                    OR (j.state = 'RUNNING' AND j.claim_until <= ?))
                  AND NOT EXISTS (
                    SELECT 1 FROM cashback_installations i WHERE i.client_id = j.client_id
                      AND i.store_id = j.store_id AND i.generation = j.generation
                      AND i.revoked_at IS NULL AND i.orders_retry_after > ?
                  )
                ORDER BY j.next_attempt, j.id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Claim(row.getLong("id"), row.getLong("store_id"),
                        row.getLong("generation"), row.getLong("order_id"), row.getLong("signal_count"),
                        row.getInt("attempts") + 1, UUID.randomUUID().toString()),
                app, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now)).stream().findFirst();
        if (candidate.isEmpty()) {
            return Optional.empty();
        }
        var job = candidate.get();
        if (job.attempt() > MAX_ATTEMPTS) {
            setState(job.id(), "FAILED", Timestamp.from(now), "LEASE_EXPIRED", false);
            return Optional.empty();
        }
        db.update("""
                UPDATE cashback_order_jobs
                SET state = 'RUNNING', attempts = ?, claim_token = ?, claim_until = ?
                WHERE id = ? AND client_id = ?
                """, job.attempt(), job.token(), Timestamp.from(now.plusSeconds(30)), job.id(), app);
        return Optional.of(job);
    }

    Optional<Credential> credential(Claim job) {
        return db.query("""
                SELECT i.token_ciphertext, i.scopes, i.orders_retry_after FROM cashback_installations i
                JOIN cashback_order_jobs j ON i.client_id = j.client_id AND i.store_id = j.store_id
                    AND i.generation = j.generation
                WHERE i.client_id = ? AND i.store_id = ? AND i.generation = ? AND i.revoked_at IS NULL
                    AND j.id = ? AND j.state = 'RUNNING' AND j.claim_token = ? AND j.claim_until > ?
                """, (row, index) -> readCredential(row), app, job.store(), job.generation(), job.id(), job.token(),
                Timestamp.from(clock.instant())).stream().findFirst().filter(value -> canReadOrders(value.scopes()));
    }

    void defer(Claim job, Instant resume) {
        db.update("""
                UPDATE cashback_order_jobs
                SET state = 'PENDING', next_attempt = ?, attempts = attempts - 1,
                    claim_token = NULL, claim_until = NULL
                WHERE id = ? AND client_id = ? AND store_id = ? AND generation = ?
                    AND state = 'RUNNING' AND claim_token = ? AND claim_until > ?
                """, Timestamp.from(resume), job.id(), app, job.store(), job.generation(), job.token(),
                Timestamp.from(clock.instant()));
    }

    @Transactional(timeout = 3)
    public void finish(Claim job, Snapshot snapshot, Failure failure) {
        finish(job, snapshot, failure, null, false);
    }

    @Transactional(timeout = 3)
    public void finish(Claim job, Snapshot snapshot, Failure failure, Evidence credit) {
        finish(job, snapshot, failure, credit, true);
    }

    private void finish(Claim job, Snapshot snapshot, Failure failure, Evidence credit, boolean assessCredit) {
        Instant now = clock.instant();
        // Na entrada, na conclusão e no reprocessamento, a instalação é bloqueada antes do pedido.
        boolean current = currentInstallation(job.store(), job.generation());
        var locked = db.query("""
                SELECT signal_count, observed_version, order_status, payment_status, paid_at
                FROM cashback_order_jobs WHERE id = ? AND client_id = ? AND store_id = ? AND generation = ?
                  AND state = 'RUNNING' AND claim_token = ? AND claim_until > ? FOR UPDATE
                """, (row, index) -> new Observation(row.getLong("signal_count"), readSnapshot(row)),
                job.id(), app, job.store(), job.generation(), job.token(), Timestamp.from(now)).stream().findFirst();
        if (locked.isEmpty()) {
            return;
        }
        if (!current) {
            setState(job.id(), "STALE", Timestamp.from(now), "OLD_INSTALLATION", false);
            return;
        }

        Observation existing = locked.get();
        if (failure == null) {
            boolean moreSignals = existing.signals() > job.signals();
            failure = observe(job, existing.snapshot(), snapshot, moreSignals ? null : credit, now, assessCredit);
            // A resposta só encerra o lote de sinais coberto pela reserva.
            if (moreSignals || failure == null) {
                setState(job.id(), moreSignals ? "PENDING" : "DONE", Timestamp.from(now), null, true);
                return;
            }
        }
        Instant due = retryAt(now, job.attempt(), failure.providerDelay());
        if ("RATE_LIMIT".equals(failure.reason())) {
            var resume = Timestamp.from(due);
            db.update("""
                    UPDATE cashback_installations
                    SET orders_retry_after = GREATEST(COALESCE(orders_retry_after, ?), ?)
                    WHERE client_id = ? AND store_id = ? AND generation = ?
                    """, resume, resume, app, job.store(), job.generation());
        }
        boolean retry = failure.retryable() && job.attempt() < MAX_ATTEMPTS;
        setState(job.id(), retry ? "PENDING" : "FAILED", Timestamp.from(due), failure.reason(), false);
    }

    private Failure observe(Claim job, Snapshot previous, Snapshot incoming, Evidence credit, Instant now,
            boolean assessCredit) {
        if (previous != null && incoming.version().isBefore(previous.version())) {
            return assessCredit && (CashbackCalculation.confirmedPayment(previous) || CashbackRefundEvidence.applies(previous))
                    ? new Failure("CREDIT_ORDER_REVISION_STALE", true, null) : null;
        }
        if (previous != null && incoming.version().equals(previous.version())) {
            if (!incoming.equals(previous)) {
                return new Failure("VERSION_CONFLICT", true, null);
            }
        } else {
            db.update("""
                    UPDATE cashback_order_jobs
                    SET observed_version = ?, order_status = ?, payment_status = ?, paid_at = ?
                    WHERE id = ? AND client_id = ?
                    """, Timestamp.from(incoming.version()), incoming.status(), incoming.paymentStatus(),
                    incoming.paidAt() == null ? null : Timestamp.from(incoming.paidAt()), job.id(), app);
        }
        if (credit == null) {
            return null;
        }
        if (credit instanceof CashbackRefundEvidence refund) {
            return ledger.reconcileRefund(job, incoming, refund, now)
                    .map(review -> new Failure(review.name(), false, null)).orElse(null);
        }
        return ledger.grant(job, incoming, credit, now)
                .map(review -> new Failure(review.name(), false, null)).orElse(null);
    }

    private void setState(long id, String state, Timestamp due, String reason, boolean resetAttempts) {
        db.update("""
                UPDATE cashback_order_jobs
                SET state = ?, next_attempt = ?, last_error = ?, claim_token = NULL, claim_until = NULL,
                    attempts = IF(?, 0, attempts)
                WHERE id = ? AND client_id = ?
                """, state, due, reason, resetAttempts, id, app);
    }

    private boolean currentInstallation(long store, long generation) {
        return db.query("""
                SELECT scopes FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL FOR UPDATE
                """, (row, index) -> canReadOrders(row.getString("scopes")), app, store, generation)
                .stream().findFirst().orElse(false);
    }

    Optional<Operations> operations(long store, long generation) {
        var route = db.query("""
                SELECT webhook_route FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                  AND webhook_route IS NOT NULL
                """, (row, index) -> row.getString("webhook_route"), app, store, generation).stream().findFirst();
        return route.map(path -> new Operations(CashbackOAuth.ORDER_WEBHOOK_PATH + path, db.query("""
                SELECT id, order_id, attempts, last_error FROM cashback_order_jobs
                WHERE client_id = ? AND store_id = ? AND generation = ? AND state = 'FAILED'
                ORDER BY id DESC LIMIT 50
                """, (row, index) -> new FailedJob(row.getLong("id"), row.getLong("order_id"),
                        row.getInt("attempts"), row.getString("last_error")), app, store, generation)));
    }

    @Transactional(timeout = 3)
    public boolean replay(long store, long generation, long job, String actor, ReplayReason reason) {
        if (!currentInstallation(store, generation)) {
            return false;
        }
        var previous = db.query("""
                SELECT attempts, last_error FROM cashback_order_jobs
                WHERE id = ? AND client_id = ? AND store_id = ? AND generation = ? AND state = 'FAILED'
                FOR UPDATE
                """, (row, index) -> new FailedJob(job, 0, row.getInt("attempts"), row.getString("last_error")),
                job, app, store, generation).stream().findFirst();
        if (previous.isEmpty()) {
            return false;
        }
        var now = Timestamp.from(clock.instant());
        db.update("""
                INSERT INTO cashback_order_replays (job_id, actor, reason, requested_at, previous_attempts, previous_error)
                VALUES (?, ?, ?, ?, ?, ?)
                """, job, actor, reason.name(), now, previous.get().attempts(), previous.get().lastError());
        setState(job, "PENDING", now, null, true);
        return true;
    }

    private static Snapshot readSnapshot(ResultSet row) throws SQLException {
        Timestamp version = row.getTimestamp("observed_version");
        if (version == null) {
            return null;
        }
        Timestamp paid = row.getTimestamp("paid_at");
        return new Snapshot(version.toInstant(), row.getString("order_status"), row.getString("payment_status"),
                paid == null ? null : paid.toInstant());
    }

    static Credential readCredential(ResultSet row) throws SQLException {
        Timestamp retryAfter = row.getTimestamp("orders_retry_after");
        return new Credential(row.getString("token_ciphertext"), row.getString("scopes"),
                retryAfter == null ? null : retryAfter.toInstant());
    }

    static Instant retryAt(Instant now, int attempt, Instant providerDelay) {
        Instant local = now.plusSeconds(10L << (attempt - 1));
        return providerDelay != null && providerDelay.isAfter(local) ? providerDelay : local;
    }

    static boolean canReadOrders(String scopes) {
        for (String scope : scopes.split(",")) {
            if ("read_orders".equals(scope) || "write_orders".equals(scope)) {
                return true;
            }
        }
        return false;
    }

    enum ReplayReason { PROVIDER_RECOVERED, CONFIGURATION_CORRECTED, OPERATOR_REVIEW }
    record Claim(long id, long store, long generation, long order, long signals, int attempt, String token) {}
    record Credential(String ciphertext, String scopes, Instant retryAfter) {
        boolean canReadCustomers() {
            return Arrays.asList(scopes.split(",")).contains("read_customers");
        }

        Instant pauseUntil(Instant now) {
            return retryAfter != null && retryAfter.isAfter(now) ? retryAfter : null;
        }
    }
    record Snapshot(Instant version, String status, String paymentStatus, Instant paidAt) {}
    record Failure(String reason, boolean retryable, Instant providerDelay) {}
    record FailedJob(long id, long order, int attempts, String lastError) {}
    record Operations(String webhookPath, List<FailedJob> failed) {}
    private record Observation(long signals, Snapshot snapshot) {}
}
