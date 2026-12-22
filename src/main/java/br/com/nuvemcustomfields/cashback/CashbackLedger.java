package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Grant;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Merchandise;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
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

    CashbackLedger(JdbcTemplate db, CashbackRules rules, String app) {
        this.db = db;
        this.rules = rules;
        this.app = app;
    }

    // The queue already holds the current installation and order lease locks.
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Review> grant(Claim job, Snapshot order, Evidence evidence, Instant now) {
        if (!CashbackCalculation.confirmedPayment(order) || alreadyGranted(job)) {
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
                insertGrant(job, order, now, buyer.customerId(), grant);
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

    private void insertGrant(Claim job, Snapshot order, Instant now, long buyer, Grant decision) {
        var registeredAt = utc(now);
        String currency = decision.currency().getCurrencyCode();
        db.update("""
                INSERT INTO cashback_credits
                    (client_id, store_id, order_id, generation, customer_id, rule_version, currency,
                     eligible_base, granted_amount, remaining_amount, state, paid_at, order_version, granted_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)
                """, app, job.store(), job.order(), job.generation(), buyer, decision.rule().number(), currency,
                decision.eligibleBase(), decision.credit(), decision.credit(), utc(order.paidAt()),
                utc(order.version()), registeredAt);
        db.update("""
                INSERT INTO cashback_credit_movements
                    (client_id, store_id, order_id, kind, source_ref, currency, amount, recorded_at)
                VALUES (?, ?, ?, 'GRANT', ?, ?, ?, ?)
                """, app, job.store(), job.order(), Long.toString(job.order()), currency, decision.credit(), registeredAt);
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
