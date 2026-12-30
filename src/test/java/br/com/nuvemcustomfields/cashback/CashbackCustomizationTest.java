package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Template;
import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class CashbackCustomizationTest {
    @Test
    void savesWidgetAndDraftsOnlyForTheActiveGenerationAndReplacesExactLanguage() {
        var source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        try {
            var db = new JdbcTemplate(source);
            db.execute("SET MODE MYSQL");
            db.execute("""
                    CREATE TABLE cashback_installations (client_id VARCHAR, store_id BIGINT,
                        generation BIGINT, revoked_at TIMESTAMP)
                    """);
            db.execute("""
                    CREATE TABLE cashback_widget_appearance (client_id VARCHAR, store_id BIGINT,
                        generation BIGINT, color VARCHAR, PRIMARY KEY (client_id, store_id, generation))
                    """);
            db.execute("""
                    CREATE TABLE cashback_notification_preferences (client_id VARCHAR, store_id BIGINT,
                        generation BIGINT, event_type VARCHAR, language VARCHAR, selected BOOLEAN,
                        subject VARCHAR, body VARCHAR, PRIMARY KEY (client_id, store_id, generation, event_type, language))
                    """);
            db.update("INSERT INTO cashback_installations VALUES ('app',1,2,NULL),('app',2,2,NULL)");
            var service = new CashbackCustomization(db);
            var current = new Installation("app", 1L, 2L);
            var old = new Installation("app", 1L, 1L);
            assertThat(service.load(current).color()).isEqualTo("#1B5E45");
            service.saveColor(current, "#abc123");
            service.saveColor(current, "#2149a1");
            service.saveTemplate(current, new Template(Trigger.PENDING, "pt", true, "Original", "{{saldo}}"));
            service.saveTemplate(current, new Template(Trigger.PENDING, "pt", false, "Novo", "{{data_liberacao}}"));
            service.saveTemplate(current, new Template(Trigger.PENDING, "es", true, "Saldo", "{{moeda}}"));
            var result = service.load(current);
            assertThat(CashbackCustomization.colorFor(db, current)).isEqualTo("#2149A1");
            assertThat(result.find(Trigger.PENDING, "pt").subject()).isEqualTo("Novo");
            assertThat(result.find(Trigger.PENDING, "pt").selected()).isFalse();
            assertThat(result.find(Trigger.PENDING, "es").selected()).isTrue();
            assertThat(service.load(new Installation("app", 2L, 2L)).templates()).isEmpty();
            assertThatThrownBy(() -> service.saveColor(old, "#FFFFFF")).isInstanceOf(SecurityException.class);
            assertThat(service.load(old).templates()).isEmpty();
            db.update("UPDATE cashback_installations SET generation = 3 WHERE store_id = 1");
            assertThat(service.load(current).templates()).isEmpty();
            assertThat(service.load(new Installation("app", 1L, 3L)).color()).isEqualTo("#1B5E45");
        } finally {
            source.shutdown();
        }
    }

    @Test
    void rejectsUnsupportedVariablesLocalesHeaderControlsAndCss() {
        for (String token : new String[]{"{{data_vencimento}}", "{{ segredo }}", "{{", "{x}"}) {
            assertThatThrownBy(() -> new Template(Trigger.PENDING, "pt", true, "Saldo", token))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new Template(Trigger.PENDING, "xx", true, "Saldo", "{{saldo}}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Template(Trigger.PENDING, "es", true, "A\r\nB", "{{saldo}}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CashbackCustomization.normalizeColor("red;display:none"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
