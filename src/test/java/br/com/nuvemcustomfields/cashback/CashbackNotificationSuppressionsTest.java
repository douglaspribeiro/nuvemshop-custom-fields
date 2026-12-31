package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackNotificationSuppressions.Reason;
import java.time.Instant;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class CashbackNotificationSuppressionsTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private JdbcTemplate db;
    private CashbackNotificationSuppressions suppressions;

    @BeforeEach
    void setUp() {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:cb_suppressions_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(dataSource);
        // Mirrors V146 + V151 columns.
        db.execute("CREATE TABLE cashback_notification_suppressions "
                + "(recipient VARCHAR(254) NOT NULL, reason VARCHAR(16), recorded_at TIMESTAMP(6) NOT NULL, "
                + "PRIMARY KEY (recipient))");
        db.execute("CREATE TABLE cashback_notification_unsubscribe_tokens "
                + "(token_hash CHAR(64) NOT NULL, recipient VARCHAR(254) NOT NULL, "
                + "created_at TIMESTAMP(6) NOT NULL, PRIMARY KEY (token_hash))");
        suppressions = new CashbackNotificationSuppressions(db, new DataSourceTransactionManager(dataSource));
    }

    @Test
    void suppressIsCaseInsensitiveIdempotentAndKeepsFirstReason() {
        assertThat(suppressions.suppress("Buyer@Example.Test", Reason.BOUNCE, NOW)).isTrue();
        assertThat(suppressions.suppress("buyer@example.test", Reason.COMPLAINT, NOW.plusSeconds(60))).isFalse();

        assertThat(suppressions.isSuppressed("BUYER@example.test")).isTrue();
        assertThat(suppressions.reasonOf("buyer@example.test")).contains(Reason.BOUNCE);
        assertThat(suppressions.isSuppressed("other@example.test")).isFalse();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM cashback_notification_suppressions", Long.class))
                .isEqualTo(1);
    }

    @Test
    void invalidAddressIsNeverSuppressed() {
        assertThat(suppressions.suppress("not-an-address", Reason.BOUNCE, NOW)).isFalse();
        assertThat(suppressions.suppress(null, Reason.BOUNCE, NOW)).isFalse();
        assertThat(suppressions.isSuppressed("not-an-address")).isFalse();
    }

    @Test
    void unsubscribeTokenSuppressesAndOnlyItsHashIsStored() {
        String token = suppressions.issueUnsubscribeToken("Buyer@Example.Test", NOW);

        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        var stored = db.queryForList("SELECT token_hash, recipient FROM cashback_notification_unsubscribe_tokens");
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).get("token_hash")).isEqualTo(CashbackNotificationSuppressions.hash(token));
        assertThat(stored.get(0).get("recipient")).isEqualTo("buyer@example.test");

        assertThat(suppressions.unsubscribe(token, NOW.plusSeconds(30))).isTrue();
        assertThat(suppressions.isSuppressed("buyer@example.test")).isTrue();
        assertThat(suppressions.reasonOf("buyer@example.test")).contains(Reason.UNSUBSCRIBE);
        // Replay of the same link stays a success and changes nothing.
        assertThat(suppressions.unsubscribe(token, NOW.plusSeconds(60))).isTrue();
    }

    @Test
    void unknownOrMalformedTokenDoesNotSuppress() {
        assertThat(suppressions.unsubscribe("B".repeat(43), NOW)).isFalse();
        assertThat(suppressions.unsubscribe("short", NOW)).isFalse();
        assertThat(suppressions.unsubscribe(null, NOW)).isFalse();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM cashback_notification_suppressions", Long.class))
                .isZero();
    }
}
