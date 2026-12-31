package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CashbackDashboard {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate query;
    private final CashbackEntitlements entitlements;
    private final Clock clock;

    @Autowired
    CashbackDashboard(JdbcTemplate db, CashbackEntitlements entitlements) {
        this(db, entitlements, Clock.systemUTC());
    }

    CashbackDashboard(JdbcTemplate db, CashbackEntitlements entitlements, Clock clock) {
        this.db = db;
        this.query = new NamedParameterJdbcTemplate(db);
        this.entitlements = entitlements;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Snapshot load(Installation scope) {
        var now = clock.instant();
        var month = utc(now).toLocalDate().withDayOfMonth(1);
        // Ciclo e franquia vêm do entitlement persistido da loja; sem ciclo
        // vigente, o painel mostra o mês calendário sem franquia configurada.
        var entitlement = entitlements.find(scope.clientId(), scope.storeId())
                .filter(value -> value.cycleContains(now));
        boolean hasCycle = entitlement.isPresent();
        var start = hasCycle ? utc(entitlement.get().cycleStart()) : month.atStartOfDay();
        var end = hasCycle ? utc(entitlement.get().cycleEnd()) : month.plusMonths(1).atStartOfDay();
        var paused = db.query("""
                SELECT CASE WHEN widget_paused_generation = generation THEN TRUE ELSE FALSE END
                FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                """, (row, index) -> row.getBoolean(1), scope.clientId(), scope.storeId(), scope.generation())
                .stream().findFirst().orElseThrow(() -> new EmptyResultDataAccessException(1));
        var args = Map.of("app", scope.clientId(), "store", scope.storeId(), "generation", scope.generation(),
                "start", start, "end", end);
        var rows = query.query("""
                WITH grants AS (
                    SELECT c.currency, c.order_id, c.granted_amount
                    FROM cashback_credits c
                    WHERE c.client_id = :app AND c.store_id = :store AND c.generation = :generation
                        AND c.granted_at >= :start AND c.granted_at < :end
                ), reversals AS (
                    SELECT a.credit_order_id, SUM(a.requested_amount) AS reversed
                    FROM grants g JOIN cashback_refund_adjustments a
                        ON a.refund_order_id = g.order_id AND a.credit_order_id = g.order_id
                    WHERE a.client_id = :app AND a.store_id = :store AND a.generation = :generation AND a.kind = 'REVERSAL'
                    GROUP BY a.credit_order_id
                ), paid AS (
                    SELECT r.currency, r.order_id, r.reservation_id, r.captured_amount
                    FROM cashback_redemptions r
                    WHERE r.client_id = :app AND r.store_id = :store AND r.generation = :generation
                        AND r.state = 'CONSUMED' AND r.order_id IS NOT NULL
                        AND r.coupon_closed_at >= :start AND r.coupon_closed_at < :end
                ), returned_cash AS (
                    SELECT a.refund_order_id, MAX(a.refunded_cash) AS refunded
                    FROM paid p JOIN cashback_refund_adjustments a ON a.refund_order_id = p.order_id
                    WHERE a.client_id = :app AND a.store_id = :store AND a.generation = :generation AND a.kind = 'RESTORATION'
                    GROUP BY a.refund_order_id
                ), used_credit AS (
                    SELECT a.reservation_id, SUM(a.amount - a.refund_accounted) AS redeemed
                    FROM cashback_redemption_allocations a JOIN paid p ON p.reservation_id = a.reservation_id
                    WHERE a.client_id = :app AND a.store_id = :store AND a.generation = :generation
                    GROUP BY a.reservation_id
                ), activity AS (
                    SELECT g.currency, GREATEST(0, g.granted_amount - COALESCE(v.reversed, 0)) AS granted,
                        0 AS redeemed, 0 AS observed, 1 AS credit_count, 0 AS order_count
                    FROM grants g LEFT JOIN reversals v ON v.credit_order_id = g.order_id
                    UNION ALL
                    SELECT p.currency, 0, COALESCE(u.redeemed, 0),
                        GREATEST(0, p.captured_amount - COALESCE(r.refunded, 0)), 0,
                        CASE WHEN p.captured_amount > COALESCE(r.refunded, 0) THEN 1 ELSE 0 END
                    FROM paid p LEFT JOIN returned_cash r ON r.refund_order_id = p.order_id
                    LEFT JOIN used_credit u ON u.reservation_id = p.reservation_id
                )
                SELECT currency, SUM(granted) AS granted, SUM(redeemed) AS redeemed, SUM(observed) AS observed,
                    SUM(credit_count) AS credit_count, SUM(order_count) AS order_count
                FROM activity GROUP BY currency ORDER BY currency
                """, args, (row, index) -> new Metrics(row.getString("currency"), row.getBigDecimal("granted"),
                row.getBigDecimal("redeemed"), row.getBigDecimal("observed"), row.getLong("credit_count"),
                row.getLong("order_count")));
        return new Snapshot(start, end, rows, hasCycle ? entitlement.get().creditLimit() : null, paused);
    }

    boolean setPaused(Installation scope, boolean paused) {
        return db.update("""
                UPDATE cashback_installations SET widget_paused_generation = ?
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                """, paused ? scope.generation() : null, scope.clientId(), scope.storeId(), scope.generation()) == 1;
    }

    record Snapshot(LocalDateTime start, LocalDateTime end, List<Metrics> metrics, Long creditLimit,
                    boolean paused) {
        public long used() {
            return metrics.stream().mapToLong(Metrics::creditCount).sum();
        }
    }

    record Metrics(String currency, BigDecimal granted, BigDecimal redeemed, BigDecimal observed,
                   long creditCount, long orderCount) {
        public int fractionDigits() {
            return Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        }

        public BigDecimal rate() {
            return granted.signum() == 0 ? null : redeemed.movePointRight(2).divide(granted, 1, RoundingMode.HALF_UP);
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
