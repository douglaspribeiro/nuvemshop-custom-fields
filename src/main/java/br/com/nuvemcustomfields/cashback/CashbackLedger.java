package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Grant;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Merchandise;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class CashbackLedger {
    private final JdbcTemplate db;
    private final CashbackRules rules;
    private final String app;
    private final CashbackRefunds refunds;
    private final CashbackEntitlements entitlements;

    CashbackLedger(JdbcTemplate db, CashbackRules rules, String app, CashbackEntitlements entitlements) {
        this.db = db;
        this.rules = rules;
        this.app = app;
        this.entitlements = entitlements;
        this.refunds = new CashbackRefunds(db, app);
    }

    // The queue already holds the current installation and order lease locks.
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Review> grant(Claim job, Snapshot order, Evidence evidence, Instant now) {
        if (!CashbackCalculation.confirmedPayment(order) || alreadyGranted(job)) {
            return Optional.empty();
        }
        // Emissão exige entitlement da loja vigente no pagamento do pedido:
        // sem entitlement, vencido ou revogado, nenhum crédito novo nasce
        // (a flag global cashback.credits.enabled sozinha não concede).
        // Estorno e liberação de crédito já emitido não passam por aqui.
        var entitlement = entitlements.activeAt(app, job.store(), order.paidAt());
        if (entitlement.isEmpty() || creditLimitReached(entitlement.get(), job.store())) {
            return Optional.empty();
        }
        var installation = new Installation(app, job.store(), job.generation());
        if (evidence instanceof Review review) {
            return rules.effectiveAt(installation, order.paidAt()).map(rule -> review);
        }

        var buyer = (Merchandise) evidence;
        Grant grant = rules.evaluateGrant(installation, order, buyer.amounts());
        return switch (grant.outcome()) {
            case ELIGIBLE -> {
                insertGrant(job, order, now, buyer, grant);
                yield Optional.empty();
            }
            case CURRENCY_MISMATCH -> Optional.of(Review.CREDIT_CURRENCY_MISMATCH);
            case REDEMPTION_UNKNOWN -> Optional.of(Review.CREDIT_DISCOUNT_UNATTRIBUTED);
            case NOT_PAID, NO_RULE, CASHBACK_USED, BELOW_MINIMUM, ZERO_CREDIT -> Optional.empty();
        };
    }

    private boolean alreadyGranted(Claim job) {
        return !db.query("""
                SELECT order_id FROM cashback_credits
                WHERE client_id = ? AND store_id = ? AND order_id = ?
                """, (row, index) -> row.getLong(1), app, job.store(), job.order()).isEmpty();
    }

    // Franquia do ciclo do entitlement, contada por loja (todas as gerações).
    // A fila já segura a trava da instalação, então concessões da mesma loja
    // são serializadas e a contagem não corre com outra emissão.
    private boolean creditLimitReached(CashbackEntitlements.Entitlement entitlement, long store) {
        if (entitlement.creditLimit() == null || entitlement.cycleStart() == null
                || entitlement.cycleEnd() == null) {
            return false;
        }
        Long used = db.queryForObject("""
                SELECT COUNT(*) FROM cashback_credits
                WHERE client_id = ? AND store_id = ? AND granted_at >= ? AND granted_at < ?
                """, Long.class, app, store, utc(entitlement.cycleStart()), utc(entitlement.cycleEnd()));
        return used != null && used >= entitlement.creditLimit();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Review> reconcileRefund(Claim job, Snapshot order, CashbackRefundEvidence evidence, Instant now) {
        return CashbackRefundEvidence.applies(order) ? refunds.reconcile(job, order, evidence, utc(now)) : Optional.empty();
    }

    private void insertGrant(Claim job, Snapshot order, Instant now, Merchandise buyer, Grant decision) {
        var registeredAt = utc(now);
        var paidAt = utc(order.paidAt());
        var settings = decision.rule().settings();
        var availableAt = paidAt.plusDays(settings.waitingDays());
        var expiresAt = availableAt.plusDays(settings.validityDays());
        Amounts amounts = buyer.amounts();
        var captured = decision.eligibleBase().add(amounts.shipping()).add(amounts.interest());
        String currency = decision.currency().getCurrencyCode();
        db.update("""
                INSERT INTO cashback_credits
                    (client_id, store_id, order_id, generation, customer_id, rule_version, currency,
                     eligible_base, granted_amount, remaining_amount, state, paid_at, order_version, granted_at,
                     available_at, expires_at, captured_amount, customer_email)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?, ?, ?, ?, ?)
                """, app, job.store(), job.order(), job.generation(), buyer.customerId(), decision.rule().number(), currency,
                decision.eligibleBase(), decision.credit(), decision.credit(), paidAt, utc(order.version()),
                registeredAt, availableAt, expiresAt, captured, buyer.email());
        recordMovement(job.store(), job.order(), "GRANT", currency, decision.credit(), registeredAt);
    }

    @Transactional(timeout = 3)
    public boolean advanceNext(Instant at) {
        var now = utc(at);
        var candidate = db.query("""
                SELECT c.store_id, c.order_id, c.generation, c.state, c.currency, c.remaining_amount, c.expires_at, c.customer_id
                FROM cashback_credits c
                JOIN cashback_installations i ON i.client_id = c.client_id AND i.store_id = c.store_id
                    AND i.generation = c.generation AND i.revoked_at IS NULL
                WHERE c.client_id = ? AND c.lifecycle_due_at <= ?
                    AND NOT EXISTS (
                        SELECT 1 FROM cashback_redemption_allocations a
                        JOIN cashback_redemptions r ON r.client_id = a.client_id AND r.store_id = a.store_id
                            AND r.generation = a.generation AND r.reservation_id = a.reservation_id
                        WHERE a.client_id = c.client_id AND a.store_id = c.store_id AND a.generation = c.generation
                            AND a.credit_order_id = c.order_id AND r.checkout_cart IS NOT NULL
                            AND r.coupon_closed_at IS NULL AND r.state IN ('RESERVED', 'INVALIDATED')
                    )
                ORDER BY c.lifecycle_due_at, c.store_id, c.order_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new DueCredit(row.getLong("store_id"), row.getLong("order_id"),
                        row.getLong("generation"), row.getString("state"), row.getString("currency"),
                        row.getBigDecimal("remaining_amount"), row.getObject("expires_at", LocalDateTime.class), row.getLong("customer_id")),
                app, now).stream().findFirst();
        if (candidate.isEmpty()) {
            return false;
        }

        var credit = candidate.get();
        // A delayed job expires an overdue pending credit directly.
        boolean expired = !now.isBefore(credit.expiresAt());
        var offset = expired ? BigDecimal.ZERO : CashbackRefundPolicy
                .balance(db, app, credit.store(), credit.customer(), credit.currency()).min(credit.remaining());
        int updated = db.update("""
                UPDATE cashback_credits
                SET state = ?, remaining_amount = ?
                WHERE client_id = ? AND store_id = ? AND order_id = ? AND generation = ? AND state = ?
                """, expired ? "EXPIRED" : "AVAILABLE", expired ? BigDecimal.ZERO : credit.remaining().subtract(offset),
                app, credit.store(), credit.order(), credit.generation(), credit.state());
        if (updated != 1) {
            throw new IllegalStateException("Crédito Cashback mudou durante a transição");
        }
        if (offset.signum() > 0) {
            CashbackRefundPolicy.record(db, app, credit.store(), credit.generation(), credit.customer(),
                    credit.currency(), "OFFSET", credit.order(), BigDecimal.ZERO, offset.negate(), now);
            recordMovement(credit.store(), credit.order(), "ADJUSTMENT", credit.currency(), offset.negate(), now);
        }
        recordMovement(credit.store(), credit.order(), expired ? "EXPIRATION" : "RELEASE",
                credit.currency(), expired ? credit.remaining().negate() : BigDecimal.ZERO, now);
        return true;
    }

    public boolean redemptionBlockedByDebt(long storeId, long customerId) {
        return CashbackRefundPolicy.blocksRedemption(db, app, storeId, customerId);
    }

    private void recordMovement(long store, long order, String kind, String currency, BigDecimal amount,
            LocalDateTime recordedAt) {
        writeMovement(db, app, store, order, kind, Long.toString(order), currency, amount, recordedAt);
    }

    static void writeMovement(JdbcTemplate db, String app, long store, long order, String kind, String reference,
            String currency, BigDecimal amount, LocalDateTime recordedAt) {
        db.update("""
                INSERT INTO cashback_credit_movements
                    (client_id, store_id, order_id, kind, source_ref, currency, amount, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, app, store, order, kind, reference, currency, amount, recordedAt);
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private record DueCredit(long store, long order, long generation, String state, String currency,
            BigDecimal remaining, LocalDateTime expiresAt, long customer) {}
}
