package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
import org.springframework.jdbc.core.JdbcTemplate;

// Called inside the order queue transaction, with the current installation already locked.
final class CashbackRefunds {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private final JdbcTemplate db;
    private final String app;
    private final CashbackRefundPolicy policies;

    CashbackRefunds(JdbcTemplate db, String app) {
        this.db = db;
        this.app = app;
        this.policies = new CashbackRefundPolicy(db);
    }

    Optional<Review> reconcile(Claim claim, Snapshot order, CashbackRefundEvidence evidence, LocalDateTime now) {
        var job = new OrderRef(claim.store(), claim.generation(), claim.order());
        var original = credit(job, job.order());
        var redemption = redemption(job);
        if (original.isEmpty() && redemption.isEmpty() && isUnpaidCancellation(order)) {
            invalidateOrderReservation(job, now);
        }
        var reversal = original.flatMap(value -> reverse(job, order, evidence, value, now));
        var restoration = redemption.flatMap(value -> restore(job, order, evidence, value, now));
        return reversal.or(() -> restoration);
    }

    private Optional<Redemption> redemption(OrderRef job) {
        return db.query("""
                SELECT reservation_id, customer_id, currency, captured_amount, merchandise_only
                FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ? AND state = 'CONSUMED'
                FOR UPDATE
                """, (row, index) -> new Redemption(row.getString("reservation_id"), row.getLong("customer_id"),
                        Currency.getInstance(row.getString("currency")), row.getBigDecimal("captured_amount"),
                        row.getBoolean("merchandise_only")), app, job.store(), job.generation(), job.order())
                .stream().findFirst();
    }

    private static boolean isUnpaidCancellation(Snapshot order) {
        return "cancelled".equals(order.status()) && order.paidAt() == null && switch (order.paymentStatus()) {
            case "authorized", "pending", "abandoned", "voided" -> true;
            default -> false;
        };
    }

    private Optional<Review> reverse(OrderRef job, Snapshot order, CashbackRefundEvidence evidence, Credit credit,
            LocalDateTime now) {
        var verified = evidence.refunded(credit.currency(), credit.captured(), order);
        var before = progress(job, "REVERSAL");
        if (verified.isEmpty() || verified.get().compareTo(before.cash()) < 0) {
            return Optional.of(Review.REFUND_EVIDENCE_INCOMPLETE);
        }
        var cash = verified.get();
        if (cash.compareTo(credit.captured()) < 0 && credit.captured().compareTo(credit.base()) != 0) {
            return Optional.of(Review.REFUND_ALLOCATION_UNCERTAIN);
        }
        if (cash.compareTo(before.cash()) == 0) {
            return before.consumed().signum() > 0 ? Optional.of(Review.REFUND_CONSUMED_REVIEW) : Optional.empty();
        }

        var availableBefore = "AVAILABLE".equals(credit.state()) ? credit.remaining() : ZERO;
        credit = expireIfDue(job, credit, now);
        var target = proportional(credit.granted(), cash, credit.captured(), credit.currency());
        var change = target.subtract(before.requested());
        var removed = credit.remaining().min(change);
        var netConsumed = netConsumed(job, job.order());
        var oldOverlap = before.requested().add(netConsumed).subtract(credit.granted()).max(ZERO);
        var newOverlap = target.add(netConsumed).subtract(credit.granted()).max(ZERO);
        var consumed = newOverlap.subtract(oldOverlap).min(change.subtract(removed));
        String state = target.compareTo(credit.granted()) == 0 && !"EXPIRED".equals(credit.state())
                ? "REVOKED" : credit.state();
        var remaining = credit.remaining().subtract(removed);
        if (removed.signum() != 0 || !state.equals(credit.state())) {
            updateCredit(job, job.order(), state, remaining);
        }
        if (change.signum() > 0 && availableBefore.compareTo(remaining) > 0) {
            invalidateUnderfundedReservations(job, remaining, now);
        }
        record(job, job.order(), "REVERSAL", cash, change, removed.negate(), consumed, credit.currency(), now);
        if (consumed.signum() > 0) {
            recordDebt(job, order, evidence, credit, cash, target, consumed, now);
        }
        return consumed.add(before.consumed()).signum() > 0
                ? Optional.of(Review.REFUND_CONSUMED_REVIEW) : Optional.empty();
    }

    private void recordDebt(OrderRef job, Snapshot order, CashbackRefundEvidence evidence, Credit credit,
            BigDecimal cash, BigDecimal target, BigDecimal consumed, LocalDateTime now) {
        if (credit.customer() <= 0) {
            return;
        }
        var versions = policies.history(app, job.store());
        var consumedFrom = target.subtract(consumed);
        var previous = consumedFrom;
        var debt = ZERO;
        var mode = CashbackRefundPolicy.Mode.ABSORB;
        for (var version : versions) {
            var beforeVersion = evidence.refundedBefore(credit.currency(), credit.captured(), order,
                    version.effectiveAt().toInstant(ZoneOffset.UTC)).orElseThrow();
            var boundary = proportional(credit.granted(), beforeVersion, credit.captured(), credit.currency())
                    .max(consumedFrom);
            if (mode == CashbackRefundPolicy.Mode.DEBT) {
                debt = debt.add(boundary.subtract(previous));
            }
            previous = boundary;
            mode = version.mode();
        }
        if (mode == CashbackRefundPolicy.Mode.DEBT) {
            debt = debt.add(target.subtract(previous));
        }
        if (debt.signum() > 0) {
            CashbackRefundPolicy.record(db, app, job.store(), job.generation(), credit.customer(),
                    credit.currency().getCurrencyCode(), "REVERSAL", job.order(), cash, debt, now);
            db.update("""
                    UPDATE cashback_redemptions
                    SET state = 'INVALIDATED', invalidated_at = ?, invalidated_by_order_id = ?
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND customer_id = ?
                        AND state = 'RESERVED'
                    """, now, job.order(), app, job.store(), job.generation(), credit.customer());
        }
    }

    private Credit expireIfDue(OrderRef job, Credit credit, LocalDateTime now) {
        if (now.isBefore(credit.expiresAt()) || credit.remaining().signum() == 0
                || !("PENDING".equals(credit.state()) || "AVAILABLE".equals(credit.state()))) {
            return credit;
        }
        updateCredit(job, job.order(), "EXPIRED", ZERO);
        CashbackLedger.writeMovement(db, app, job.store(), job.order(), "EXPIRATION", Long.toString(job.order()),
                credit.currency().getCurrencyCode(), credit.remaining().negate(), now);
        return new Credit(credit.customer(), credit.currency(), credit.base(), credit.captured(), credit.granted(),
                ZERO, "EXPIRED", credit.expiresAt(), credit.manualDelta());
    }

    private Optional<Review> restore(OrderRef job, Snapshot order, CashbackRefundEvidence evidence, Redemption redemption,
            LocalDateTime now) {
        var verified = evidence.refunded(redemption.currency(), redemption.captured(), order);
        var before = progress(job, "RESTORATION");
        if (verified.isEmpty() || verified.get().compareTo(before.cash()) < 0) {
            return Optional.of(Review.REFUND_EVIDENCE_INCOMPLETE);
        }
        var cash = verified.get();
        if (cash.compareTo(redemption.captured()) < 0 && !redemption.merchandiseOnly()) {
            return Optional.of(Review.REFUND_ALLOCATION_UNCERTAIN);
        }
        if (cash.compareTo(before.cash()) > 0) {
            var allocations = allocations(job, redemption);
            if (allocations.isEmpty()) {
                return Optional.of(Review.REFUND_REDEMPTION_REVIEW);
            }
            var used = allocations.stream().map(Allocation::amount).reduce(ZERO, BigDecimal::add);
            var target = proportional(used, cash, redemption.captured(), redemption.currency());
            var changes = new ArrayList<Restoration>();
            for (Allocation allocation : allocations) {
                var eligible = target.min(allocation.amount());
                target = target.subtract(eligible);
                var credit = credit(job, allocation.order()).orElse(null);
                if (credit == null || credit.customer() != redemption.customer()
                        || !credit.currency().equals(redemption.currency()) || eligible.compareTo(allocation.accounted()) < 0) {
                    return Optional.of(Review.REFUND_REDEMPTION_REVIEW);
                }
                changes.add(new Restoration(allocation, credit, eligible.subtract(allocation.accounted())));
            }
            for (Restoration change : changes) {
                var allocation = change.allocation();
                if (change.amount().signum() > 0) {
                    requireOne(db.update("""
                            UPDATE cashback_redemption_allocations SET refund_accounted = ?
                            WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                                AND credit_order_id = ? AND refund_accounted = ?
                            """, allocation.accounted().add(change.amount()), app, job.store(), job.generation(),
                            redemption.reservation(), allocation.order(), allocation.accounted()));
                }
                record(job, allocation.order(), "RESTORATION", cash, change.amount(), ZERO, ZERO,
                        change.credit().currency(), now);
            }
        }
        return Optional.of(Review.REFUND_REDEMPTION_REVIEW);
    }

    boolean approve(MerchantOperator operator, long order, UUID request, String reason, BigDecimal amount,
            LocalDateTime now) {
        var scope = operator.installation();
        var job = new OrderRef(scope.storeId(), scope.generation(), order);
        var existing = db.query("""
                SELECT refund_order_id, operator_name, reason, amount FROM cashback_manual_restorations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND request_id = ?
                """, (row, index) -> row.getLong(1) == order && operator.name().equals(row.getString(2))
                && reason.equals(row.getString(3)) && amount.compareTo(row.getBigDecimal(4)) == 0,
                app, job.store(), job.generation(), request.toString());
        if (!existing.isEmpty()) {
            return existing.getFirst();
        }

        var redemption = redemption(job).orElse(null);
        var cash = progress(job, "RESTORATION").cash();
        if (redemption == null || cash.signum() <= 0
                || amount.stripTrailingZeros().scale() > redemption.currency().getDefaultFractionDigits()) {
            return false;
        }

        var allocations = allocations(job, redemption);
        var outstanding = amount;
        var changes = new ArrayList<Restoration>();
        for (Allocation allocation : allocations) {
            var credit = credit(job, allocation.order()).orElse(null);
            if (credit == null || credit.customer() != redemption.customer()
                    || !credit.currency().equals(redemption.currency())) {
                return false;
            }
            if (!"AVAILABLE".equals(credit.state()) || !now.isBefore(credit.expiresAt())) {
                continue;
            }
            var room = credit.granted().add(credit.manualDelta()).subtract(reversedAmount(job, allocation.order()))
                    .subtract(credit.remaining()).subtract(netConsumed(job, allocation.order())).max(ZERO);
            var approved = db.queryForObject("""
                    SELECT COALESCE(SUM(amount), 0) FROM cashback_manual_restoration_items
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND refund_order_id = ? AND credit_order_id = ?
                    """, BigDecimal.class, app, job.store(), job.generation(), order, allocation.order());
            var legacy = db.queryForObject("""
                    SELECT COALESCE(SUM(balance_delta), 0) FROM cashback_refund_adjustments
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND refund_order_id = ?
                        AND credit_order_id = ? AND kind = 'RESTORATION'
                    """, BigDecimal.class, app, job.store(), job.generation(), order, allocation.order());
            var restored = allocation.accounted().subtract(approved).subtract(legacy).max(ZERO)
                    .min(room).min(outstanding);
            if (restored.signum() > 0) {
                changes.add(new Restoration(allocation, credit, restored));
                outstanding = outstanding.subtract(restored);
            }
        }
        if (outstanding.signum() != 0) {
            return false;
        }

        requireOne(db.update("""
                INSERT INTO cashback_manual_restorations
                    (client_id, store_id, generation, request_id, refund_order_id, operator_name, reason,
                     currency, amount, verified_cash, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, app, job.store(), job.generation(), request.toString(), order, operator.name(), reason,
                redemption.currency().getCurrencyCode(), amount, cash, now));
        for (Restoration change : changes) {
            var allocation = change.allocation();
            var credit = change.credit();
            updateCredit(job, allocation.order(), credit.state(), credit.remaining().add(change.amount()));
            requireOne(db.update("""
                    INSERT INTO cashback_manual_restoration_items
                        (client_id, store_id, generation, request_id, refund_order_id, credit_order_id, amount)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, app, job.store(), job.generation(), request.toString(), order, allocation.order(),
                    change.amount()));
            CashbackLedger.writeMovement(db, app, job.store(), allocation.order(), "RESTORATION",
                    request + ":" + allocation.order(), credit.currency().getCurrencyCode(), change.amount(), now);
        }
        return true;
    }

    private void invalidateOrderReservation(OrderRef job, LocalDateTime now) {
        db.update("""
                UPDATE cashback_redemptions r
                SET r.state = 'INVALIDATED', r.invalidated_at = ?, r.invalidated_by_order_id = ?
                WHERE r.client_id = ? AND r.store_id = ? AND r.generation = ? AND r.state = 'RESERVED'
                    AND r.order_id = ?
                """, now, job.order(), app, job.store(), job.generation(), job.order());
    }

    private void invalidateUnderfundedReservations(OrderRef job, BigDecimal remaining, LocalDateTime now) {
        var reserved = db.queryForObject("""
                SELECT COALESCE(SUM(a.amount), 0)
                FROM cashback_redemption_allocations a
                JOIN cashback_redemptions r ON r.client_id = a.client_id AND r.store_id = a.store_id
                    AND r.generation = a.generation AND r.reservation_id = a.reservation_id
                    AND r.state = 'RESERVED'
                WHERE a.client_id = ? AND a.store_id = ? AND a.generation = ? AND a.credit_order_id = ?
                """, BigDecimal.class, app, job.store(), job.generation(), job.order());
        if (reserved.compareTo(remaining) <= 0) {
            return;
        }
        db.update("""
                UPDATE cashback_redemptions r
                SET r.state = 'INVALIDATED', r.invalidated_at = ?, r.invalidated_by_order_id = ?
                WHERE r.client_id = ? AND r.store_id = ? AND r.generation = ? AND r.state = 'RESERVED'
                    AND EXISTS (
                        SELECT 1 FROM cashback_redemption_allocations a
                        WHERE a.client_id = r.client_id AND a.store_id = r.store_id AND a.generation = r.generation
                            AND a.reservation_id = r.reservation_id AND a.credit_order_id = ?
                    )
                """, now, job.order(), app, job.store(), job.generation(), job.order());
    }

    private Optional<Credit> credit(OrderRef job, long order) {
        return db.query("""
                SELECT customer_id, currency, eligible_base, captured_amount, granted_amount, remaining_amount,
                    state, expires_at, manual_delta
                FROM cashback_credits
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ?
                FOR UPDATE
                """, (row, index) -> new Credit(row.getLong("customer_id"), Currency.getInstance(row.getString("currency")),
                        row.getBigDecimal("eligible_base"), row.getBigDecimal("captured_amount"),
                        row.getBigDecimal("granted_amount"), row.getBigDecimal("remaining_amount"),
                        row.getString("state"), row.getObject("expires_at", LocalDateTime.class), row.getBigDecimal("manual_delta")),
                app, job.store(), job.generation(), order).stream().findFirst();
    }

    private List<Allocation> allocations(OrderRef job, Redemption redemption) {
        return db.query("""
                SELECT credit_order_id, amount, refund_accounted
                FROM cashback_redemption_allocations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                ORDER BY credit_order_id FOR UPDATE
                """, (row, index) -> new Allocation(row.getLong("credit_order_id"), row.getBigDecimal("amount"),
                        row.getBigDecimal("refund_accounted")), app, job.store(), job.generation(), redemption.reservation());
    }

    private BigDecimal netConsumed(OrderRef job, long creditOrder) {
        var redeemed = db.queryForObject("""
                SELECT COALESCE(SUM(a.amount - a.refund_accounted), 0)
                FROM cashback_redemption_allocations a
                JOIN cashback_redemptions r ON r.client_id = a.client_id AND r.store_id = a.store_id
                    AND r.generation = a.generation AND r.reservation_id = a.reservation_id
                    AND r.state = 'CONSUMED'
                WHERE a.client_id = ? AND a.store_id = ? AND a.generation = ? AND a.credit_order_id = ?
                """, BigDecimal.class, app, job.store(), job.generation(), creditOrder);
        var offset = db.queryForObject("""
                SELECT COALESCE(-SUM(amount), 0) FROM cashback_debt_movements
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ? AND kind = 'OFFSET'
                """, BigDecimal.class, app, job.store(), job.generation(), creditOrder);
        return offset == null ? redeemed : redeemed.add(offset);
    }

    private BigDecimal reversedAmount(OrderRef job, long creditOrder) {
        return progress(job.store(), job.generation(), creditOrder, "REVERSAL").requested();
    }

    private Progress progress(OrderRef job, String kind) {
        return progress(job.store(), job.generation(), job.order(), kind);
    }

    private Progress progress(long store, long generation, long order, String kind) {
        return db.queryForObject("""
                SELECT COALESCE(MAX(refunded_cash), 0), COALESCE(SUM(requested_amount), 0),
                    COALESCE(SUM(balance_delta), 0), COALESCE(SUM(already_consumed), 0)
                FROM cashback_refund_adjustments
                WHERE client_id = ? AND store_id = ? AND generation = ? AND refund_order_id = ? AND kind = ?
                """, (row, index) -> new Progress(row.getBigDecimal(1), row.getBigDecimal(2), row.getBigDecimal(3),
                        row.getBigDecimal(4)), app, store, generation, order, kind);
    }

    private void updateCredit(OrderRef job, long order, String state, BigDecimal remaining) {
        requireOne(db.update("""
                UPDATE cashback_credits SET state = ?, remaining_amount = ?
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ?
                """, state, remaining, app, job.store(), job.generation(), order));
    }

    private void record(OrderRef job, long order, String kind, BigDecimal cash, BigDecimal requested, BigDecimal balance,
            BigDecimal consumed, Currency currency, LocalDateTime now) {
        requireOne(db.update("""
                INSERT INTO cashback_refund_adjustments (client_id, store_id, generation, refund_order_id,
                    credit_order_id, kind, refunded_cash, requested_amount, balance_delta, already_consumed, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, app, job.store(), job.generation(), job.order(), order, kind, cash, requested, balance,
                consumed, now));
        if (balance.signum() != 0) {
            String reference = job.order() + ":" + order + ":" + cash.toPlainString();
            CashbackLedger.writeMovement(db, app, job.store(), order, kind, reference, currency.getCurrencyCode(),
                    balance, now);
        }
    }

    private static void requireOne(int updated) {
        if (updated != 1) {
            throw new IllegalStateException("Alteração incompleta na conciliação de Cashback");
        }
    }

    static BigDecimal proportional(BigDecimal original, BigDecimal refunded, BigDecimal captured, Currency currency) {
        return original.multiply(refunded).divide(captured, currency.getDefaultFractionDigits(), RoundingMode.DOWN);
    }

    private record Credit(long customer, Currency currency, BigDecimal base, BigDecimal captured, BigDecimal granted,
            BigDecimal remaining, String state, LocalDateTime expiresAt, BigDecimal manualDelta) {}

    private record Redemption(String reservation, long customer, Currency currency, BigDecimal captured,
            boolean merchandiseOnly) {}

    private record Allocation(long order, BigDecimal amount, BigDecimal accounted) {}

    private record Restoration(Allocation allocation, Credit credit, BigDecimal amount) {}

    private record OrderRef(long store, long generation, long order) {}

    private record Progress(BigDecimal cash, BigDecimal requested, BigDecimal balance, BigDecimal consumed) {}
}
