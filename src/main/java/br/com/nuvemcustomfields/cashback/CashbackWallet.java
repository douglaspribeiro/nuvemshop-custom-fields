package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class CashbackWallet {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    static final String RESERVED_FOR_CREDIT = """
            COALESCE((SELECT SUM(a.amount)
                FROM cashback_redemption_allocations a
                JOIN cashback_redemptions r ON r.client_id = a.client_id AND r.store_id = a.store_id
                    AND r.generation = a.generation AND r.reservation_id = a.reservation_id
                WHERE a.client_id = c.client_id AND a.store_id = c.store_id AND a.generation = c.generation
                    AND a.credit_order_id = c.order_id AND r.coupon_closed_at IS NULL
                    AND (r.state = 'RESERVED' OR (r.state = 'INVALIDATED' AND r.checkout_cart IS NOT NULL))), 0)
            """;
    private static final String SCOPE = "client_id = ? AND store_id = ? AND generation = ?";
    private final JdbcTemplate db;
    private final Clock clock;
    private final CashbackPanelAccess access;

    CashbackWallet(JdbcTemplate db, Clock clock, CashbackPanelAccess access) {
        this.db = db;
        this.clock = clock;
        this.access = access;
    }

    static String normalizedEmail(String raw) {
        if (raw == null || raw.length() > 254) {
            return null;
        }
        String email = raw.strip().toLowerCase(Locale.ROOT);
        return email.matches("[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+\\.[^@\\s\\p{Cntrl}]+") ? email : null;
    }

    @Transactional(timeout = 3, readOnly = true)
    public List<Balance> search(Installation scope, String query) {
        if (query == null || query.length() > 254) {
            throw new IllegalArgumentException();
        }
        String value = query.strip();
        List<Long> buyers;
        if (value.matches("[1-9][0-9]{0,18}")) {
            buyers = buyersByOrder(scope, Long.parseLong(value));
        } else {
            String email = normalizedEmail(value);
            if (email == null) {
                throw new IllegalArgumentException();
            }
            buyers = db.queryForList("""
                    SELECT DISTINCT c.customer_id FROM cashback_credits c
                    JOIN cashback_installations i ON i.client_id = c.client_id AND i.store_id = c.store_id
                        AND i.generation = c.generation AND i.revoked_at IS NULL
                    WHERE c.client_id = ? AND c.store_id = ? AND c.generation = ? AND c.customer_email = ?
                      AND c.customer_email = (SELECT newer.customer_email FROM cashback_credits newer
                          WHERE newer.client_id = c.client_id AND newer.store_id = c.store_id
                            AND newer.generation = c.generation AND newer.customer_id = c.customer_id
                            AND newer.customer_email IS NOT NULL
                          ORDER BY newer.paid_at DESC, newer.order_id DESC LIMIT 1)
                    LIMIT 2
                    """, Long.class, scope.clientId(), scope.storeId(), scope.generation(), email);
        }
        if (buyers.size() > 1) {
            throw new IllegalArgumentException();
        }
        return buyers.isEmpty() ? List.of() : balances(scope, buyers.getFirst(), now());
    }

    private List<Long> buyersByOrder(Installation scope, long order) {
        return db.queryForList("""
                SELECT DISTINCT buyer.customer_id FROM (
                    SELECT client_id, store_id, generation, customer_id FROM cashback_credits
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ?
                    UNION ALL
                    SELECT client_id, store_id, generation, customer_id FROM cashback_redemptions
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ? AND state = 'CONSUMED'
                ) buyer
                JOIN cashback_installations i ON i.client_id = buyer.client_id AND i.store_id = buyer.store_id
                    AND i.generation = buyer.generation AND i.revoked_at IS NULL
                LIMIT 2
                """, Long.class, scope.clientId(), scope.storeId(), scope.generation(), order,
                scope.clientId(), scope.storeId(), scope.generation(), order);
    }

    private List<Balance> balances(Installation scope, long buyer, LocalDateTime now) {
        return db.query("""
                SELECT currency, SUM(pending) AS pending, SUM(available) AS available, SUM(redeemed) AS redeemed,
                       MIN(CASE WHEN pending > 0 OR available > 0 THEN expires_at END) AS next_expiration
                FROM (
                    SELECT c.currency, c.expires_at,
                        CASE WHEN c.state = 'PENDING' AND c.expires_at > ? THEN c.remaining_amount ELSE 0 END AS pending,
                        CASE WHEN c.state = 'AVAILABLE' AND c.expires_at > ?
                            THEN GREATEST(0, c.remaining_amount - (%s)) ELSE 0 END AS available,
                        0 AS redeemed
                    FROM cashback_credits c
                    WHERE c.client_id = ? AND c.store_id = ? AND c.generation = ? AND c.customer_id = ?
                    UNION ALL
                    SELECT r.currency, NULL, 0, 0, SUM(a.amount - a.refund_accounted)
                    FROM cashback_redemptions r
                    JOIN cashback_redemption_allocations a ON a.client_id = r.client_id AND a.store_id = r.store_id
                        AND a.generation = r.generation AND a.reservation_id = r.reservation_id
                    WHERE r.client_id = ? AND r.store_id = ? AND r.generation = ? AND r.customer_id = ?
                        AND r.state = 'CONSUMED'
                    GROUP BY r.currency
                ) wallet
                GROUP BY currency ORDER BY currency
                """.formatted(RESERVED_FOR_CREDIT), (row, index) -> new Balance(row.getString("currency"),
                row.getBigDecimal("pending"), row.getBigDecimal("available"), row.getBigDecimal("redeemed"),
                row.getObject("next_expiration", LocalDateTime.class)),
                now, now, scope.clientId(), scope.storeId(), scope.generation(), buyer,
                scope.clientId(), scope.storeId(), scope.generation(), buyer);
    }

    @Transactional(timeout = 3)
    public void adjust(Installation scope, MerchantOperator operator, long order, UUID request, BigDecimal amount,
                       String rawReason) {
        if (operator == null || !scope.equals(operator.installation()) || !access.canAdjust(scope)
                || db.queryForList("SELECT generation FROM cashback_installations WHERE " + SCOPE
                        + " AND revoked_at IS NULL FOR UPDATE", Long.class,
                        scope.clientId(), scope.storeId(), scope.generation()).isEmpty()) {
            throw new SecurityException();
        }
        String reason = rawReason == null ? "" : rawReason.strip();
        if (reason.isBlank() || reason.length() > 500 || order <= 0 || request == null
                || amount == null || amount.signum() == 0) {
            throw new IllegalArgumentException();
        }

        String reference = request.toString();
        String actor = operator.getName();
        var prior = db.query("""
                SELECT credit_order_id, merchant_actor, amount, reason FROM cashback_manual_adjustments
                WHERE client_id = ? AND store_id = ? AND generation = ? AND request_ref = ?
                """, (row, index) -> new Adjustment(row.getLong(1), row.getString(2), row.getBigDecimal(3),
                row.getString(4)), scope.clientId(), scope.storeId(), scope.generation(), reference).stream().findFirst();
        if (prior.isPresent()) {
            var saved = prior.get();
            if (saved.order() == order && saved.actor().equals(actor) && saved.amount().compareTo(amount) == 0
                    && saved.reason().equals(reason)) {
                return;
            }
            throw new IllegalArgumentException();
        }

        var credit = db.query("""
                SELECT c.currency, c.remaining_amount, c.manual_delta, (%s) AS reserved,
                    c.state, c.expires_at,
                    COALESCE((SELECT SUM(f.requested_amount) FROM cashback_refund_adjustments f
                        WHERE f.client_id = c.client_id AND f.store_id = c.store_id AND f.generation = c.generation
                            AND f.credit_order_id = c.order_id AND f.kind = 'REVERSAL'), 0) AS reversed,
                    COALESCE((SELECT SUM(a.amount - a.refund_accounted)
                        FROM cashback_redemption_allocations a
                        JOIN cashback_redemptions r ON r.client_id = a.client_id AND r.store_id = a.store_id
                            AND r.generation = a.generation AND r.reservation_id = a.reservation_id
                        WHERE a.client_id = c.client_id AND a.store_id = c.store_id AND a.generation = c.generation
                            AND a.credit_order_id = c.order_id AND r.state = 'CONSUMED'), 0) AS redeemed,
                    c.granted_amount
                FROM cashback_credits c
                WHERE c.client_id = ? AND c.store_id = ? AND c.generation = ? AND c.order_id = ?
                FOR UPDATE
                """.formatted(RESERVED_FOR_CREDIT), (row, index) -> credit(row), scope.clientId(), scope.storeId(),
                scope.generation(), order).stream().findFirst().orElseThrow(IllegalArgumentException::new);

        LocalDateTime at = now();
        var delta = CashbackCalculation.money(amount.abs(), Currency.getInstance(credit.currency()))
                .multiply(BigDecimal.valueOf(amount.signum()));
        var remaining = adjustedBalance(credit, delta, at);
        if (db.update("""
                UPDATE cashback_credits SET remaining_amount = ?, manual_delta = manual_delta + ?
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ?
                """, remaining, delta, scope.clientId(), scope.storeId(), scope.generation(), order) != 1) {
            throw new IllegalStateException();
        }
        db.update("""
                INSERT INTO cashback_manual_adjustments
                    (client_id, store_id, generation, request_ref, credit_order_id, merchant_actor, reason, currency,
                     amount, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, scope.clientId(), scope.storeId(), scope.generation(), reference, order, actor, reason,
                credit.currency(), delta, at);
        CashbackLedger.writeMovement(db, scope.clientId(), scope.storeId(), order, "ADJUSTMENT",
                "manual:" + scope.generation() + ":" + reference, credit.currency(), delta, at);
    }

    static BigDecimal adjustedBalance(Credit credit, BigDecimal delta, LocalDateTime now) {
        var remaining = credit.remaining().add(delta);
        boolean active = "PENDING".equals(credit.state()) || "AVAILABLE".equals(credit.state());
        var ceiling = credit.granted().subtract(credit.reversed()).subtract(credit.redeemed()).max(ZERO);
        if (!active || !now.isBefore(credit.expires()) || remaining.compareTo(credit.reserved()) < 0
                || (delta.signum() > 0 && (remaining.compareTo(ceiling) > 0
                    || credit.manualDelta().add(delta).signum() > 0))) {
            throw new IllegalArgumentException();
        }
        return remaining;
    }

    private static Credit credit(ResultSet row) throws SQLException {
        return new Credit(row.getString("currency"), row.getBigDecimal("remaining_amount"),
                row.getBigDecimal("manual_delta"), row.getBigDecimal("reserved"), row.getString("state"),
                row.getObject("expires_at", LocalDateTime.class), row.getBigDecimal("reversed"),
                row.getBigDecimal("redeemed"), row.getBigDecimal("granted_amount"));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    record Balance(String currency, BigDecimal pending, BigDecimal available, BigDecimal redeemed,
                   LocalDateTime nextExpiration) {
        public int fractionDigits() {
            return Currency.getInstance(currency).getDefaultFractionDigits();
        }
    }

    private record Adjustment(long order, String actor, BigDecimal amount, String reason) {}

    record Credit(String currency, BigDecimal remaining, BigDecimal manualDelta, BigDecimal reserved,
                  String state, LocalDateTime expires, BigDecimal reversed, BigDecimal redeemed, BigDecimal granted) {}
}
