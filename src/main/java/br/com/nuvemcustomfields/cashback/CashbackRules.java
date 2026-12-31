package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Grant;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class CashbackRules {
    private final JdbcTemplate db;
    private final Clock clock;
    private final String clientId;
    private final CashbackEarnOnRedemptionPolicy earnOnRedemption;

    CashbackRules(JdbcTemplate db, Clock clock, String clientId,
                  CashbackEarnOnRedemptionPolicy earnOnRedemption) {
        this.db = db;
        this.clock = clock;
        this.clientId = clientId;
        this.earnOnRedemption = earnOnRedemption;
    }

    // Version 1: net merchandise, excluding shipping/interest. Whether an order
    // paid with Cashback earns again is the merchant setting (default yes).
    enum Policy { NET_MERCHANDISE_NO_CASHBACK }

    record Settings(Currency currency, BigDecimal earnPercent, BigDecimal minimumProducts,
            int waitingDays, int validityDays, BigDecimal redemptionCapPercent) {
        Settings {
            earnPercent = percentage(earnPercent);
            minimumProducts = CashbackCalculation.money(minimumProducts, currency);
            redemptionCapPercent = percentage(redemptionCapPercent);
            if (waitingDays < 0 || validityDays <= 0) {
                throw new IllegalArgumentException("Prazos de Cashback inválidos");
            }
        }

        private static BigDecimal percentage(BigDecimal value) {
            if (value.signum() < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new IllegalArgumentException("Percentual fora do intervalo de 0 a 100");
            }
            return value.setScale(4, RoundingMode.UNNECESSARY);
        }
    }

    record Version(Installation installation, long number, Instant effectiveFrom, Policy policy, Settings settings) {}

    @Transactional(timeout = 2)
    public Version addVersion(Installation installation, Settings settings) {
        return addVersion(installation, settings, null);
    }

    @Transactional(timeout = 2)
    public Version addVersion(Installation installation, Settings settings, Long expectedVersion) {
        if (!clientId.equals(installation.clientId()) || db.query("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                FOR UPDATE
                """, (row, index) -> row.getLong(1), clientId, installation.storeId(),
                installation.generation()).isEmpty()) {
            throw new IllegalArgumentException("Instalação Cashback inválida");
        }

        var latest = db.query("""
                SELECT version, effective_from FROM cashback_rule_versions
                WHERE client_id = ? AND store_id = ? AND generation = ?
                ORDER BY version DESC LIMIT 1 FOR UPDATE
                """, (row, index) -> new Revision(row.getLong("version"), instant(row, "effective_from")),
                clientId, installation.storeId(), installation.generation()).stream().findFirst();
        long current = latest.map(Revision::number).orElse(0L);
        if (expectedVersion != null && expectedVersion != current) {
            throw new IllegalStateException("A regra de Cashback foi atualizada em outra sessão");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (latest.isPresent() && !now.isAfter(latest.get().effectiveFrom())) {
            throw new IllegalStateException("A nova regra precisa vigorar após a versão anterior");
        }
        long version = latest.map(revision -> Math.incrementExact(revision.number())).orElse(1L);
        var policy = Policy.NET_MERCHANDISE_NO_CASHBACK;
        db.update("""
                INSERT INTO cashback_rule_versions
                (client_id, store_id, generation, version, effective_from, policy, currency,
                earn_percent, minimum_products, waiting_days, validity_days, redemption_cap_percent)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, clientId, installation.storeId(), installation.generation(), version, utc(now),
                policy.name(), settings.currency().getCurrencyCode(), settings.earnPercent(), settings.minimumProducts(),
                settings.waitingDays(), settings.validityDays(), settings.redemptionCapPercent());
        return new Version(installation, version, now, policy, settings);
    }

    public Optional<Version> current(Installation installation) {
        return effectiveAt(installation, clock.instant());
    }

    Optional<Version> effectiveAt(Installation installation, Instant at) {
        if (!clientId.equals(installation.clientId())) {
            return Optional.empty();
        }
        return db.query("""
                SELECT r.version, r.effective_from, r.policy, r.currency, r.earn_percent, r.minimum_products,
                       r.waiting_days, r.validity_days, r.redemption_cap_percent
                FROM cashback_rule_versions r
                JOIN cashback_installations i
                  ON i.client_id = r.client_id AND i.store_id = r.store_id AND i.generation = r.generation
                WHERE r.client_id = ? AND r.store_id = ? AND r.generation = ? AND i.revoked_at IS NULL
                  AND r.effective_from <= ?
                ORDER BY r.effective_from DESC LIMIT 1
                """, (row, index) -> new Version(installation, row.getLong("version"),
                        instant(row, "effective_from"), Policy.valueOf(row.getString("policy")), readSettings(row)),
                clientId, installation.storeId(), installation.generation(),
                utc(at.truncatedTo(ChronoUnit.MICROS))).stream().findFirst();
    }

    Grant evaluateGrant(Installation installation, Snapshot payment, Amounts amounts) {
        var applied = CashbackCalculation.confirmedPayment(payment) ? effectiveAt(installation, payment.paidAt())
                : Optional.<Version>empty();
        boolean earn = !CashbackCalculation.confirmedPayment(payment)
                || earnOnRedemption.enabledAt(clientId, installation.storeId(), payment.paidAt());
        return CashbackCalculation.grant(payment, amounts, applied, earn);
    }

    private static Settings readSettings(ResultSet row) throws SQLException {
        return new Settings(Currency.getInstance(row.getString("currency")), row.getBigDecimal("earn_percent"),
                row.getBigDecimal("minimum_products"), row.getInt("waiting_days"), row.getInt("validity_days"),
                row.getBigDecimal("redemption_cap_percent"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private record Revision(long number, Instant effectiveFrom) {}
}
