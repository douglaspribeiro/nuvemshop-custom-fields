package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CashbackRefundPolicy {
    enum Mode { ABSORB, DEBT }

    record Version(LocalDateTime effectiveAt, Mode mode) {}

    private final JdbcTemplate db;

    CashbackRefundPolicy(JdbcTemplate db) {
        this.db = db;
    }

    List<Version> history(String app, long store) {
        return db.query("""
                SELECT effective_at, policy FROM cashback_refund_policies
                WHERE client_id = ? AND store_id = ? ORDER BY effective_at
                """, (row, index) -> new Version(row.getObject(1, LocalDateTime.class),
                Mode.valueOf(row.getString(2))), app, store);
    }

    Mode current(Installation installation) {
        return history(installation.clientId(), installation.storeId()).stream().reduce((older, newer) -> newer)
                .map(Version::mode).orElse(Mode.ABSORB);
    }

    @Transactional
    public boolean save(Installation installation, Mode mode) {
        var active = db.query("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL FOR UPDATE
                """, (row, index) -> row.getLong(1), installation.clientId(), installation.storeId(),
                installation.generation());
        if (active.isEmpty()) {
            return false;
        }
        var versions = history(installation.clientId(), installation.storeId());
        if (versions.isEmpty() || versions.getLast().mode() != mode) {
            db.update("""
                    INSERT INTO cashback_refund_policies (client_id, store_id, generation, effective_at, policy)
                    VALUES (?, ?, ?, UTC_TIMESTAMP(6), ?)
                    """, installation.clientId(), installation.storeId(), installation.generation(), mode.name());
        }
        return true;
    }

    static boolean blocksRedemption(JdbcTemplate db, String app, long store, long customer) {
        return !db.query("""
                SELECT currency FROM cashback_debt_movements
                WHERE client_id = ? AND store_id = ? AND customer_id = ?
                GROUP BY currency HAVING SUM(amount) > 0
                """, (row, index) -> row.getString(1), app, store, customer).isEmpty();
    }

    static BigDecimal balance(JdbcTemplate db, String app, long store, long customer, String currency) {
        var balance = db.queryForObject("""
                SELECT COALESCE(SUM(amount), 0) FROM cashback_debt_movements
                WHERE client_id = ? AND store_id = ? AND customer_id = ? AND currency = ?
                """, BigDecimal.class, app, store, customer, currency);
        return balance == null ? BigDecimal.ZERO : balance.max(BigDecimal.ZERO);
    }

    static void record(JdbcTemplate db, String app, long store, long generation, long customer, String currency,
            String kind, long order, BigDecimal reference, BigDecimal amount, LocalDateTime now) {
        if (db.update("""
                INSERT INTO cashback_debt_movements
                    (client_id, store_id, generation, customer_id, currency, kind, order_id, source_ref, amount, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, app, store, generation, customer, currency, kind, order, reference, amount, now) != 1) {
            throw new IllegalStateException("Não foi possível registrar o movimento do saldo devedor Cashback");
        }
    }
}
