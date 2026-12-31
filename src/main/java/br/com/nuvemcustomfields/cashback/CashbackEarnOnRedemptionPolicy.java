package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configuração do lojista: pedido pago usando cashback gera novo cashback?
 * Padrão <b>sim</b> (sem linha na tabela). Versionada por vigência, como a
 * política de estorno: a concessão usa a configuração vigente no pagamento
 * do pedido, então trocar a chave não reescreve pedidos já pagos.
 */
@Service
class CashbackEarnOnRedemptionPolicy {
    record Version(LocalDateTime effectiveAt, boolean earnOnRedemption) {}

    private final JdbcTemplate db;

    CashbackEarnOnRedemptionPolicy(JdbcTemplate db) {
        this.db = db;
    }

    List<Version> history(String app, long store) {
        return db.query("""
                SELECT effective_at, earn_on_redemption FROM cashback_earn_on_redemption_policies
                WHERE client_id = ? AND store_id = ? ORDER BY effective_at
                """, (row, index) -> new Version(row.getObject(1, LocalDateTime.class),
                row.getBoolean(2)), app, store);
    }

    boolean current(Installation installation) {
        return history(installation.clientId(), installation.storeId()).stream()
                .reduce((older, newer) -> newer).map(Version::earnOnRedemption).orElse(true);
    }

    boolean enabledAt(String app, long store, Instant at) {
        var paidAt = LocalDateTime.ofInstant(at.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        return history(app, store).stream()
                .filter(version -> !version.effectiveAt().isAfter(paidAt))
                .reduce((older, newer) -> newer).map(Version::earnOnRedemption).orElse(true);
    }

    @Transactional
    public boolean save(Installation installation, boolean earnOnRedemption) {
        var active = db.query("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL FOR UPDATE
                """, (row, index) -> row.getLong(1), installation.clientId(), installation.storeId(),
                installation.generation());
        if (active.isEmpty()) {
            return false;
        }
        var versions = history(installation.clientId(), installation.storeId());
        boolean current = versions.isEmpty() || versions.getLast().earnOnRedemption();
        if (current != earnOnRedemption) {
            var effectiveAt = LocalDateTime.ofInstant(
                    Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
            if (!versions.isEmpty() && !effectiveAt.isAfter(versions.getLast().effectiveAt())) {
                effectiveAt = versions.getLast().effectiveAt().plusNanos(1000);
            }
            db.update("""
                    INSERT INTO cashback_earn_on_redemption_policies
                        (client_id, store_id, generation, effective_at, earn_on_redemption)
                    VALUES (?, ?, ?, ?, ?)
                    """, installation.clientId(), installation.storeId(), installation.generation(),
                    effectiveAt, earnOnRedemption);
        }
        return true;
    }
}
