package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackEntitlements.State;
import br.com.nuvemcustomfields.cashback.CashbackEntitlements.Status;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class CashbackEntitlementsTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final String APP = "721";

    @Test
    void migrationBackfillsLegacyCourtesyForActiveInstallationsAndRevokedForUninstalled() {
        var source = database();
        var db = new JdbcTemplate(source);
        db.execute("""
                CREATE TABLE cashback_installations (client_id VARCHAR(19), store_id BIGINT,
                    installed_at TIMESTAMP, generation BIGINT, revoked_at TIMESTAMP,
                    webhook_route VARCHAR(36))
                """);
        db.update("INSERT INTO cashback_installations VALUES (?, 991, ?, 3, NULL, ?)",
                APP, java.sql.Timestamp.from(NOW.minusSeconds(86400)), UUID.randomUUID().toString());
        db.update("INSERT INTO cashback_installations VALUES (?, 992, ?, 1, ?, ?)",
                APP, java.sql.Timestamp.from(NOW.minusSeconds(86400)),
                java.sql.Timestamp.from(NOW.minusSeconds(3600)), UUID.randomUUID().toString());

        // H2 não tem UTC_TIMESTAMP do MySQL; alias só para o teste da migração.
        db.execute("CREATE ALIAS UTC_TIMESTAMP AS $$ java.sql.Timestamp utc(int p) "
                + "{ return java.sql.Timestamp.from(java.time.Instant.now()); } $$");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V153__cashback_entitlements.sql")).execute(source);

        var entitlements = entitlements(db, 14);
        var legacy = entitlements.find(APP, 991).orElseThrow();
        assertThat(legacy.state()).isEqualTo(State.COURTESY);
        assertThat(legacy.source()).isEqualTo("LEGACY_INSTALLATION");
        assertThat(legacy.grantedGeneration()).isEqualTo(3L);
        // Cortesia legada é limitada, nunca eterna.
        assertThat(legacy.validUntil()).isNotNull()
                .isAfter(Instant.now().plusSeconds(89L * 86400))
                .isBefore(Instant.now().plusSeconds(91L * 86400));
        assertThat(entitlements.status(APP, 992, NOW)).isEqualTo(Status.REVOKED);
        assertThat(entitlements.status(APP, 993, NOW)).isEqualTo(Status.NONE);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM cashback_entitlement_events "
                + "WHERE kind = 'LEGACY_MIGRATION'", Long.class)).isEqualTo(2L);
    }

    @Test
    void trialStartsOncePerStoreAndReinstallNeverRestartsOrDropsIt() {
        var source = database();
        var db = new JdbcTemplate(source);
        createTables(db);
        var entitlements = entitlements(db, 14);

        var first = entitlements.ensureOnInstall(new Installation(APP, 991, 1)).orElseThrow();
        assertThat(first.state()).isEqualTo(State.TRIAL);
        assertThat(first.validUntil()).isEqualTo(NOW.plusSeconds(14L * 86400));
        assertThat(entitlements.allows(APP, 991, NOW.plusSeconds(13L * 86400))).isTrue();
        assertThat(entitlements.status(APP, 991, NOW.plusSeconds(14L * 86400)))
                .isEqualTo(Status.EXPIRED);

        // Reinstalar (nova geração) preserva o mesmo trial vencido.
        var later = new CashbackEntitlements(db,
                Clock.fixed(NOW.plusSeconds(30L * 86400), ZoneOffset.UTC), 14);
        var reinstalled = later.ensureOnInstall(new Installation(APP, 991, 2)).orElseThrow();
        assertThat(reinstalled.trialStartedAt()).isEqualTo(NOW);
        assertThat(reinstalled.validUntil()).isEqualTo(first.validUntil());
        assertThat(reinstalled.grantedGeneration()).isEqualTo(1L);
        assertThat(later.allows(APP, 991, NOW.plusSeconds(30L * 86400))).isFalse();
    }

    @Test
    void zeroTrialDaysInstallsWithoutGrantingAnything() {
        var source = database();
        var db = new JdbcTemplate(source);
        createTables(db);
        var entitlements = entitlements(db, 0);
        assertThat(entitlements.ensureOnInstall(new Installation(APP, 991, 1))).isEmpty();
        assertThat(entitlements.allows(APP, 991, NOW)).isFalse();
    }

    @Test
    void courtesyActivationAndRevocationArePersistedWithAuditEvents() {
        var source = database();
        var db = new JdbcTemplate(source);
        createTables(db);
        var entitlements = entitlements(db, 14);

        var courtesy = entitlements.grantCourtesy(APP, 991, 2L, NOW.plusSeconds(86400), "ops:ana");
        assertThat(courtesy.statusAt(NOW)).isEqualTo(Status.COURTESY);
        assertThat(entitlements.setWalletAdjustments(APP, 991, true, "ops:ana")).isTrue();
        assertThat(entitlements.find(APP, 991).orElseThrow().walletAdjustments()).isTrue();

        var active = entitlements.activate(APP, 991, 2L, "PRO", NOW, NOW.plusSeconds(30L * 86400),
                100L, NOW, NOW.plusSeconds(30L * 86400), "BILLING", "billing");
        assertThat(active.statusAt(NOW)).isEqualTo(Status.ACTIVE);
        assertThat(active.plan()).isEqualTo("PRO");
        assertThat(active.creditLimit()).isEqualTo(100L);
        // Ativar não apaga o histórico do trial nem os ajustes habilitados.
        assertThat(active.walletAdjustments()).isTrue();

        assertThat(entitlements.revoke(APP, 991, "CANCELLED", "ops:ana")).isTrue();
        assertThat(entitlements.revoke(APP, 991, "CANCELLED", "ops:ana")).isFalse();
        assertThat(entitlements.status(APP, 991, NOW)).isEqualTo(Status.REVOKED);
        assertThat(entitlements.allows(APP, 991, NOW)).isFalse();

        assertThat(db.queryForList("SELECT kind FROM cashback_entitlement_events ORDER BY id",
                String.class)).containsExactly("COURTESY_GRANTED", "WALLET_ADJUSTMENTS_ENABLED",
                "ACTIVATED", "REVOKED");
    }

    @Test
    void uninstallRevokesInstallationAndEntitlementAndReinstallDoesNotRestore() {
        var source = database();
        var db = new JdbcTemplate(source);
        createTables(db);
        var route = UUID.randomUUID();
        db.update("INSERT INTO cashback_installations (client_id, store_id, generation, revoked_at, webhook_route) "
                + "VALUES (?, 991, 2, NULL, ?)", APP, route.toString());
        var entitlements = entitlements(db, 14);
        entitlements.ensureOnInstall(new Installation(APP, 991, 2));
        assertThat(entitlements.allows(APP, 991, NOW)).isTrue();

        assertThat(entitlements.revokeOnUninstall(APP, 991, UUID.randomUUID())).isFalse();
        assertThat(entitlements.allows(APP, 991, NOW)).isTrue();

        assertThat(entitlements.revokeOnUninstall(APP, 991, route)).isTrue();
        assertThat(entitlements.revokeOnUninstall(APP, 991, route)).isTrue();
        assertThat(entitlements.status(APP, 991, NOW)).isEqualTo(Status.REVOKED);
        assertThat(db.queryForObject("SELECT revoked_at FROM cashback_installations "
                + "WHERE store_id = 991", java.sql.Timestamp.class)).isNotNull();

        // Reinstalar não restaura nem reinicia o trial: precisa nova concessão.
        entitlements.ensureOnInstall(new Installation(APP, 991, 3));
        assertThat(entitlements.status(APP, 991, NOW)).isEqualTo(Status.REVOKED);
        entitlements.grantCourtesy(APP, 991, 3L, NOW.plusSeconds(86400), "ops:ana");
        assertThat(entitlements.allows(APP, 991, NOW)).isTrue();
    }

    @Test
    void entitlementIsIsolatedPerAppAndStore() {
        var source = database();
        var db = new JdbcTemplate(source);
        createTables(db);
        var entitlements = entitlements(db, 14);
        entitlements.grantCourtesy(APP, 991, 1L, null, "ops:ana");
        assertThat(entitlements.allows(APP, 991, NOW)).isTrue();
        assertThat(entitlements.allows(APP, 992, NOW)).isFalse();
        assertThat(entitlements.allows("999", 991, NOW)).isFalse();
        // Cortesia sem vencimento só existe por concessão explícita.
        assertThat(entitlements.find(APP, 991).orElseThrow().validUntil()).isNull();
    }

    private static CashbackEntitlements entitlements(JdbcTemplate db, int trialDays) {
        return new CashbackEntitlements(db, Clock.fixed(NOW, ZoneOffset.UTC), trialDays);
    }

    private static JdbcDataSource database() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:entitlements_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return source;
    }

    private static void createTables(JdbcTemplate db) {
        db.execute("""
                CREATE TABLE cashback_installations (client_id VARCHAR(19), store_id BIGINT,
                    generation BIGINT, revoked_at TIMESTAMP, webhook_route VARCHAR(36),
                    installed_at TIMESTAMP)
                """);
        // H2 não tem UTC_TIMESTAMP do MySQL; alias só para o teste da migração.
        db.execute("CREATE ALIAS UTC_TIMESTAMP AS $$ java.sql.Timestamp utc(int p) "
                + "{ return java.sql.Timestamp.from(java.time.Instant.now()); } $$");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V153__cashback_entitlements.sql"))
                .execute(db.getDataSource());
        // O backfill da migração não deve interferir nestes cenários.
        db.update("DELETE FROM cashback_entitlement_events");
        db.update("DELETE FROM cashback_entitlements");
    }
}
