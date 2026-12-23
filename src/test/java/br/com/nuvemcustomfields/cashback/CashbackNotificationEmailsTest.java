package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Template;
import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.ResourceBundle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class CashbackNotificationEmailsTest {
    private static final Installation SCOPE = new Installation("app", 1, 2);
    private static final Instant PENDING = Instant.parse("2026-02-05T12:00:00Z");
    private static final Instant RELEASED = Instant.parse("2026-02-07T15:00:00Z");
    private static final Instant EXPIRING = Instant.parse("2026-02-18T14:00:00Z");
    private final StoreRepository stores = mock(StoreRepository.class);
    private EmbeddedDatabase source;
    private JdbcTemplate db;
    private CashbackCustomization customization;
    private CashbackNotificationEmails emails;

    @BeforeEach
    void setUp() {
        source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        db = new JdbcTemplate(source);
        db.execute("SET MODE MYSQL");
        db.execute("""
                CREATE TABLE cashback_installations (client_id VARCHAR, store_id BIGINT,
                    generation BIGINT, revoked_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_notification_preferences (client_id VARCHAR, store_id BIGINT,
                    generation BIGINT, event_type VARCHAR, language VARCHAR, selected BOOLEAN,
                    subject VARCHAR, body VARCHAR, PRIMARY KEY (client_id, store_id, generation, event_type, language))
                """);
        db.execute("""
                CREATE TABLE cashback_credits (client_id VARCHAR, store_id BIGINT, generation BIGINT, order_id BIGINT,
                    customer_email VARCHAR, currency VARCHAR, remaining_amount DECIMAL(16,4),
                    available_at TIMESTAMP, expires_at TIMESTAMP, state VARCHAR)
                """);
        db.update("INSERT INTO cashback_installations VALUES ('app', 1, 2, NULL), ('app', 2, 2, NULL)");
        db.update("""
                INSERT INTO cashback_credits VALUES ('app', 1, 2, 9, 'buyer@example.test', 'BRL', 1234.56,
                    '2026-02-07 14:00:00', '2026-02-20 14:00:00', 'PENDING')
                """);
        customization = new CashbackCustomization(db);
        emails = new CashbackNotificationEmails(db, stores);
        market("BR");
    }

    @AfterEach
    void tearDown() {
        source.shutdown();
    }

    @ParameterizedTest
    @CsvSource({
            "BR,BRL,pt,'1.234,56',Seu Cashback está pendente,Seu Cashback está disponível,Seu Cashback vence em breve",
            "MX,MXN,es,'1,234.56',Tu Cashback está pendiente,Tu Cashback está disponible,Tu Cashback vence pronto",
            "AR,ARS,es,'1.234,56',Tu Cashback está pendiente,Tu Cashback está disponible,Tu Cashback vence pronto"
    })
    void preparesAllThreeDefaultMessagesInTheStoreMarket(String country, String currency, String language,
                                                           String amount, String pendingSubject, String availableSubject,
                                                           String expiringSubject) {
        market(country);
        db.update("UPDATE cashback_credits SET currency = ?", currency);
        for (Trigger trigger : Trigger.values()) {
            enableDefault(trigger, language);
        }
        var pending = emails.prepare(SCOPE, 9, Trigger.PENDING, PENDING).orElseThrow();
        assertThat(pending.recipient()).isEqualTo("buyer@example.test");
        assertThat(pending.subject()).isEqualTo(pendingSubject);
        assertThat(pending.text()).contains(amount + " " + currency, "UTC").doesNotContain("{{");

        db.update("UPDATE cashback_credits SET state = 'AVAILABLE'");
        var available = emails.prepare(SCOPE, 9, Trigger.AVAILABLE, RELEASED).orElseThrow();
        var expiring = emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING).orElseThrow();
        assertThat(available.subject()).isEqualTo(availableSubject);
        assertThat(expiring.subject()).isEqualTo(expiringSubject);
        assertThat(available.text()).contains(amount + " " + currency, "UTC").doesNotContain("{{");
        assertThat(expiring.text()).contains(amount + " " + currency, "UTC").doesNotContain("{{");
        assertThat(expiring.toString()).doesNotContain(expiring.recipient(), expiring.subject(), expiring.text());
    }

    @Test
    void requiresSelectionForExactTriggerLanguageAndInstallation() {
        enableDefault(Trigger.PENDING, "es");
        assertThat(emails.prepare(SCOPE, 9, Trigger.PENDING, PENDING)).isEmpty();
        customization.saveTemplate(SCOPE, new Template(Trigger.PENDING, "pt", false, "Saldo", "Crédito {{saldo}}"));
        assertThat(emails.prepare(SCOPE, 9, Trigger.PENDING, PENDING)).isEmpty();
        customization.saveTemplate(SCOPE, new Template(Trigger.PENDING, "pt", true, "Crédito em {{moeda}}", "{{saldo}}"));
        assertThat(emails.prepare(SCOPE, 9, Trigger.PENDING, PENDING).orElseThrow().subject()).isEqualTo("Crédito em BRL");
        assertThat(emails.prepare(SCOPE, 9, Trigger.AVAILABLE, PENDING)).isEmpty();
        assertThat(emails.prepare(new Installation("app", 1, 1), 9, Trigger.PENDING, PENDING)).isEmpty();
        var otherStore = new Store();
        otherStore.setStoreCountryCode("BR");
        when(stores.findActiveByStoreId(2L)).thenReturn(Optional.of(otherStore));
        assertThat(emails.prepare(new Installation("app", 2, 2), 9, Trigger.PENDING, PENDING)).isEmpty();
        db.update("UPDATE cashback_installations SET revoked_at = CURRENT_TIMESTAMP WHERE store_id = 1");
        assertThat(emails.prepare(SCOPE, 9, Trigger.PENDING, PENDING)).isEmpty();
    }

    @Test
    void skipsLatePendingExpiredEmptyAndUnaddressableCredits() {
        enableDefault(Trigger.PENDING, "pt");
        enableDefault(Trigger.EXPIRING, "pt");
        assertThat(emails.prepare(SCOPE, 9, Trigger.PENDING, RELEASED)).isEmpty();
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING)).isEmpty();
        db.update("UPDATE cashback_credits SET state = 'REVOKED'");
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING)).isEmpty();
        db.update("UPDATE cashback_credits SET state = 'AVAILABLE'");
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, Instant.parse("2026-02-20T14:00:00Z"))).isEmpty();
        db.update("UPDATE cashback_credits SET remaining_amount = 0");
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING)).isEmpty();
        db.update("UPDATE cashback_credits SET remaining_amount = 20, customer_email = NULL");
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING)).isEmpty();
        db.update("UPDATE cashback_credits SET customer_email = ?", "Buyer <buyer@example.test>");
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING)).isEmpty();
        db.update("UPDATE cashback_credits SET customer_email = 'buyer@example.test'");
        market(null);
        assertThat(emails.prepare(SCOPE, 9, Trigger.EXPIRING, EXPIRING)).isEmpty();
    }

    private void market(String country) {
        var store = new Store();
        store.setStoreCountryCode(country);
        when(stores.findActiveByStoreId(1L)).thenReturn(Optional.of(store));
    }

    private void enableDefault(Trigger trigger, String language) {
        var bundle = ResourceBundle.getBundle("messages", Locale.ROOT);
        String key = "cashback.custom.default." + trigger.name() + "." + language;
        customization.saveTemplate(SCOPE,
                new Template(trigger, language, true, bundle.getString(key + ".subject"), bundle.getString(key + ".body")));
    }
}
