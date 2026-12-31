package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class CashbackEarnOnRedemptionPolicyTest {
    private static final String APP = "721";
    private static final Installation SCOPE = new Installation(APP, 991, 2);

    @Test
    void defaultsToYesAndAppliesTheVersionEffectiveAtPaymentTime() {
        var db = database();
        var policy = new CashbackEarnOnRedemptionPolicy(db);

        // Sem configuração gravada, o padrão do lojista é sim.
        assertThat(policy.current(SCOPE)).isTrue();
        assertThat(policy.enabledAt(APP, 991, Instant.now())).isTrue();

        assertThat(policy.save(SCOPE, false)).isTrue();
        assertThat(policy.current(SCOPE)).isFalse();
        // Pedido pago antes da troca segue a configuração da época (sim);
        // pago depois, não gera.
        assertThat(policy.enabledAt(APP, 991, Instant.now().minusSeconds(3600))).isTrue();
        assertThat(policy.enabledAt(APP, 991, Instant.now().plusSeconds(3600))).isFalse();

        // Salvar o mesmo valor não cria versão nova.
        assertThat(policy.save(SCOPE, false)).isTrue();
        assertThat(policy.history(APP, 991)).hasSize(1);

        assertThat(policy.save(SCOPE, true)).isTrue();
        assertThat(policy.current(SCOPE)).isTrue();
        assertThat(policy.history(APP, 991)).hasSize(2);
    }

    @Test
    void staleGenerationOrOtherStoreCannotChangeTheSetting() {
        var db = database();
        var policy = new CashbackEarnOnRedemptionPolicy(db);
        assertThat(policy.save(new Installation(APP, 991, 1), false)).isFalse();
        assertThat(policy.save(new Installation(APP, 992, 2), false)).isFalse();
        assertThat(policy.current(SCOPE)).isTrue();
        assertThat(policy.history(APP, 991)).isEmpty();
    }

    private static JdbcTemplate database() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:earn_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var db = new JdbcTemplate(source);
        db.execute("""
                CREATE TABLE cashback_installations (client_id VARCHAR(19), store_id BIGINT,
                    generation BIGINT, revoked_at TIMESTAMP, webhook_route VARCHAR(36),
                    installed_at TIMESTAMP)
                """);
        db.update("INSERT INTO cashback_installations (client_id, store_id, generation, installed_at) "
                + "VALUES (?, 991, 2, CURRENT_TIMESTAMP)", APP);
        // H2 não tem UTC_TIMESTAMP do MySQL; alias só para o teste da migração.
        db.execute("CREATE ALIAS UTC_TIMESTAMP AS $$ java.sql.Timestamp utc(int p) "
                + "{ return java.sql.Timestamp.from(java.time.Instant.now()); } $$");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V153__cashback_entitlements.sql")).execute(source);
        return db;
    }
}
