package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

class CashbackManualRestorations {
    private final JdbcTemplate db;
    private final String app;
    private final Clock clock;
    private final CashbackRefunds refunds;

    CashbackManualRestorations(JdbcTemplate db, String app, Clock clock) {
        this.db = db;
        this.app = app;
        this.clock = clock;
        this.refunds = new CashbackRefunds(db, app);
    }

    @Transactional
    public boolean restore(MerchantOperator operator, long order, UUID request, String reason, BigDecimal amount) {
        var scope = operator.installation();
        if (!app.equals(scope.clientId()) || order <= 0 || amount.signum() <= 0
                || amount.precision() - amount.scale() > 15 || amount.scale() > 4
                || reason.isBlank() || reason.length() > 500) {
            return false;
        }
        var active = db.query("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL FOR UPDATE
                """, (row, index) -> row.getLong(1), app, scope.storeId(), scope.generation());
        return !active.isEmpty() && refunds.approve(operator, order, request, reason.strip(), amount, LocalDateTime.now(clock));
    }
}
