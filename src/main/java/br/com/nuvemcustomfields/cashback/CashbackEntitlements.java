package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Entitlement persistido do Cashback, por loja (não por geração), sem billing.
 *
 * <p>Substitui a configuração sintética {@code cashback.panel.test-subscriptions}:
 * painel, emissão de créditos e resgate consultam esta tabela. Reinstalar
 * (nova geração) não derruba nem reinicia o entitlement; desinstalar revoga.
 * Sem linha, vencido ou revogado, a operação é negada (fail-closed) e o
 * painel mostra paywall. A cobrança real (etapa 3b) concede via
 * {@link #activate}; cortesia e trial são concedidos sem gateway.
 */
@Component
class CashbackEntitlements {
    enum State { TRIAL, ACTIVE, COURTESY, REVOKED }

    enum Status {
        NONE, TRIAL, ACTIVE, COURTESY, EXPIRED, REVOKED;

        boolean allowsOperation() {
            return this == TRIAL || this == ACTIVE || this == COURTESY;
        }
    }

    record Entitlement(String clientId, long storeId, State state, String plan, Long creditLimit,
                       Instant cycleStart, Instant cycleEnd, boolean walletAdjustments,
                       Instant validFrom, Instant validUntil, Instant trialStartedAt,
                       Instant revokedAt, String source, Long grantedGeneration) {

        Status statusAt(Instant at) {
            if (state == State.REVOKED || revokedAt != null) {
                return Status.REVOKED;
            }
            if (at.isBefore(validFrom)) {
                return Status.NONE;
            }
            if (validUntil != null && !at.isBefore(validUntil)) {
                return Status.EXPIRED;
            }
            return Status.valueOf(state.name());
        }

        boolean allowsAt(Instant at) {
            return statusAt(at).allowsOperation();
        }

        boolean cycleContains(Instant at) {
            return cycleStart != null && cycleEnd != null
                    && !at.isBefore(cycleStart) && at.isBefore(cycleEnd);
        }
    }

    private final JdbcTemplate db;
    private final Clock clock;
    private final int trialDays;

    @Autowired
    CashbackEntitlements(JdbcTemplate db,
                         @Value("${cashback.entitlement.trial-days:14}") int trialDays) {
        this(db, Clock.systemUTC(), trialDays);
    }

    CashbackEntitlements(JdbcTemplate db, Clock clock, int trialDays) {
        if (trialDays < 0 || trialDays > 90) {
            throw new IllegalArgumentException("cashback.entitlement.trial-days fora de 0..90");
        }
        this.db = db;
        this.clock = clock;
        this.trialDays = trialDays;
    }

    Optional<Entitlement> find(String clientId, long storeId) {
        return db.query("""
                SELECT client_id, store_id, state, plan, credit_limit, cycle_start, cycle_end,
                       wallet_adjustments, valid_from, valid_until, trial_started_at, revoked_at,
                       source, granted_generation
                FROM cashback_entitlements WHERE client_id = ? AND store_id = ?
                """, (row, index) -> read(row), clientId, storeId).stream().findFirst();
    }

    Status status(String clientId, long storeId, Instant at) {
        return find(clientId, storeId).map(entitlement -> entitlement.statusAt(at)).orElse(Status.NONE);
    }

    boolean allows(String clientId, long storeId, Instant at) {
        return status(clientId, storeId, at).allowsOperation();
    }

    boolean isCurrentInstallation(Installation installation) {
        return !db.query("""
                SELECT generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                """, (row, index) -> row.getLong("generation"),
                installation.clientId(), installation.storeId(), installation.generation()).isEmpty();
    }

    Optional<Entitlement> activeAt(String clientId, long storeId, Instant at) {
        return find(clientId, storeId).filter(entitlement -> entitlement.allowsAt(at));
    }

    /**
     * Primeira instalação da loja abre o trial uma única vez. Reinstalação,
     * inclusive depois de vencido ou revogado, nunca reinicia o trial nem
     * altera o entitlement existente. Com {@code trial-days=0}, instalar não
     * concede nada (paywall até uma concessão explícita).
     */
    @Transactional(timeout = 3)
    Optional<Entitlement> ensureOnInstall(Installation installation) {
        if (trialDays == 0) {
            return find(installation.clientId(), installation.storeId());
        }
        Instant now = clock.instant();
        Instant until = now.plus(trialDays, ChronoUnit.DAYS);
        int inserted = db.update("""
                INSERT INTO cashback_entitlements
                    (client_id, store_id, state, plan, credit_limit, cycle_start, cycle_end,
                     wallet_adjustments, valid_from, valid_until, trial_started_at, revoked_at,
                     revocation_reason, source, granted_generation, created_at, updated_at)
                VALUES (?, ?, 'TRIAL', NULL, NULL, ?, ?, FALSE, ?, ?, ?, NULL, NULL,
                        'INSTALL_TRIAL', ?, ?, ?)
                ON DUPLICATE KEY UPDATE client_id = client_id
                """, installation.clientId(), installation.storeId(), utc(now), utc(until), utc(now),
                utc(until), utc(now), installation.generation(), utc(now), utc(now));
        if (inserted == 1) {
            recordEvent(installation.clientId(), installation.storeId(), "TRIAL_STARTED",
                    State.TRIAL, until, "INSTALL_TRIAL", "oauth-install", now);
        }
        return find(installation.clientId(), installation.storeId());
    }

    /** Cortesia explícita (piloto/legado), com ou sem vencimento. Sem cobrança. */
    @Transactional(timeout = 3)
    Entitlement grantCourtesy(String clientId, long storeId, Long generation, Instant validUntil,
                              String actor) {
        Instant now = clock.instant();
        if (validUntil != null && !validUntil.isAfter(now)) {
            throw new IllegalArgumentException("Cortesia Cashback já vencida");
        }
        return upsert(clientId, storeId, State.COURTESY, null, null, null, null,
                now, validUntil, generation, "MANUAL_COURTESY", actor, "COURTESY_GRANTED", now);
    }

    /**
     * Ativação paga. É o ponto que o billing da etapa 3b vai chamar após
     * confirmar a cobrança; nesta etapa nenhum gateway chama isto.
     */
    @Transactional(timeout = 3)
    Entitlement activate(String clientId, long storeId, Long generation, String plan,
                         Instant validFrom, Instant validUntil, Long creditLimit,
                         Instant cycleStart, Instant cycleEnd, String source, String actor) {
        if (plan == null || !plan.matches("START|PRO|ESCALA")
                || validFrom == null || validUntil == null || !validUntil.isAfter(validFrom)
                || (creditLimit != null && creditLimit < 0)
                || (cycleStart == null) != (cycleEnd == null)
                || (cycleStart != null && !cycleEnd.isAfter(cycleStart))) {
            throw new IllegalArgumentException("Ativação de entitlement Cashback inválida");
        }
        return upsert(clientId, storeId, State.ACTIVE, plan, creditLimit, cycleStart, cycleEnd,
                validFrom, validUntil, generation, source, actor, "ACTIVATED", clock.instant());
    }

    @Transactional(timeout = 3)
    boolean setWalletAdjustments(String clientId, long storeId, boolean enabled, String actor) {
        Instant now = clock.instant();
        int updated = db.update("""
                UPDATE cashback_entitlements SET wallet_adjustments = ?, updated_at = ?
                WHERE client_id = ? AND store_id = ?
                """, enabled, utc(now), clientId, storeId);
        if (updated == 1) {
            find(clientId, storeId).ifPresent(entitlement -> recordEvent(clientId, storeId,
                    enabled ? "WALLET_ADJUSTMENTS_ENABLED" : "WALLET_ADJUSTMENTS_DISABLED",
                    entitlement.state(), entitlement.validUntil(), entitlement.source(), actor, now));
        }
        return updated == 1;
    }

    /** Revogação explícita (cancelamento manual/futuro billing). Idempotente. */
    @Transactional(timeout = 3)
    boolean revoke(String clientId, long storeId, String reason, String actor) {
        Instant now = clock.instant();
        int updated = db.update("""
                UPDATE cashback_entitlements
                SET state = 'REVOKED', revoked_at = ?, revocation_reason = ?, updated_at = ?
                WHERE client_id = ? AND store_id = ? AND state <> 'REVOKED'
                """, utc(now), reason, utc(now), clientId, storeId);
        if (updated == 1) {
            recordEvent(clientId, storeId, "REVOKED", State.REVOKED, null, "REVOCATION", actor, now);
        }
        return updated == 1;
    }

    /**
     * Desinstalação confirmada por webhook assinado: revoga a instalação e o
     * entitlement na mesma transação. A rota identifica a instalação; uma
     * rota desconhecida não revoga nada. Repetir o webhook é idempotente.
     * Reinstalar depois não restaura o entitlement (trial não reinicia);
     * é preciso uma nova concessão.
     */
    @Transactional(timeout = 3)
    boolean revokeOnUninstall(String clientId, long storeId, UUID route) {
        var installation = db.query("""
                SELECT generation, revoked_at FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND webhook_route = ? FOR UPDATE
                """, (row, index) -> row.getObject("revoked_at") != null,
                clientId, storeId, route.toString()).stream().findFirst();
        if (installation.isEmpty()) {
            return false;
        }
        Instant now = clock.instant();
        if (!installation.get()) {
            db.update("""
                    UPDATE cashback_installations SET revoked_at = ?
                    WHERE client_id = ? AND store_id = ? AND webhook_route = ?
                    """, utc(now), clientId, storeId, route.toString());
        }
        revoke(clientId, storeId, "UNINSTALLED", "webhook:app/uninstalled");
        return true;
    }

    private Entitlement upsert(String clientId, long storeId, State state, String plan, Long creditLimit,
                               Instant cycleStart, Instant cycleEnd, Instant validFrom, Instant validUntil,
                               Long generation, String source, String actor, String eventKind, Instant now) {
        var cycleStartAt = cycleStart == null ? null : utc(cycleStart);
        var cycleEndAt = cycleEnd == null ? null : utc(cycleEnd);
        var validUntilAt = validUntil == null ? null : utc(validUntil);
        db.update("""
                INSERT INTO cashback_entitlements
                    (client_id, store_id, state, plan, credit_limit, cycle_start, cycle_end,
                     wallet_adjustments, valid_from, valid_until, trial_started_at, revoked_at,
                     revocation_reason, source, granted_generation, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, FALSE, ?, ?, NULL, NULL, NULL, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE state = ?, plan = ?, credit_limit = ?,
                    cycle_start = ?, cycle_end = ?, valid_from = ?, valid_until = ?,
                    revoked_at = NULL, revocation_reason = NULL, source = ?,
                    granted_generation = ?, updated_at = ?
                """, clientId, storeId, state.name(), plan, creditLimit, cycleStartAt, cycleEndAt,
                utc(validFrom), validUntilAt, source, generation, utc(now), utc(now),
                state.name(), plan, creditLimit, cycleStartAt, cycleEndAt, utc(validFrom),
                validUntilAt, source, generation, utc(now));
        recordEvent(clientId, storeId, eventKind, state, validUntil, source, actor, now);
        return find(clientId, storeId).orElseThrow(() -> new IllegalStateException(
                "Entitlement Cashback não persistido"));
    }

    private void recordEvent(String clientId, long storeId, String kind, State state,
                             Instant validUntil, String source, String actor, Instant now) {
        db.update("""
                INSERT INTO cashback_entitlement_events
                    (client_id, store_id, kind, state, valid_until, source, actor, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, clientId, storeId, kind, state.name(),
                validUntil == null ? null : utc(validUntil), source, actor, utc(now));
    }

    private static Entitlement read(ResultSet row) throws SQLException {
        return new Entitlement(row.getString("client_id"), row.getLong("store_id"),
                State.valueOf(row.getString("state")), row.getString("plan"),
                row.getObject("credit_limit", Long.class),
                instant(row, "cycle_start"), instant(row, "cycle_end"),
                row.getBoolean("wallet_adjustments"),
                instant(row, "valid_from"), instant(row, "valid_until"),
                instant(row, "trial_started_at"), instant(row, "revoked_at"),
                row.getString("source"), row.getObject("granted_generation", Long.class));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        LocalDateTime value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
