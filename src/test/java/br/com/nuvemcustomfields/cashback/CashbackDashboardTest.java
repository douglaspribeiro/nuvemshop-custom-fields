package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class CashbackDashboardTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Installation SCOPE = new Installation("app", 1, 2);

    @Test
    void reconcilesKnownOrdersByCurrencyWithoutDoubleCountingRefundsOrOtherInstallations() {
        var source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        try {
            var db = new JdbcTemplate(source);
            createTables(db);
            db.update("""
                    INSERT INTO cashback_installations VALUES ('app',1,2,NULL,NULL), ('app',2,2,NULL,NULL)
                    """);
            db.update("""
                    INSERT INTO cashback_credits VALUES
                    ('app',1,2,1,'BRL',100,'2026-11-25 06:00:00'), ('app',1,2,2,'BRL',50,'2026-12-11 00:00:00'),
                    ('app',1,2,3,'ARS',200,'2026-12-11 00:00:00'), ('app',1,1,4,'BRL',500,'2026-12-11 00:00:00'),
                    ('app',2,2,5,'BRL',500,'2026-12-11 00:00:00'), ('other',1,2,6,'BRL',500,'2026-12-11 00:00:00'),
                    ('app',1,2,7,'BRL',500,'2026-12-25 06:00:00'),
                    ('app',1,2,8,'BRL',500,'2026-11-25 05:59:59')
                    """);
            db.update("""
                    INSERT INTO cashback_redemptions VALUES
                    ('app',1,2,'a',11,'BRL','CONSUMED',500,'2026-12-12 00:00:00'),
                    ('app',1,2,'b',12,'BRL','CONSUMED',50,'2026-12-12 00:00:00'),
                    ('app',1,2,'c',13,'BRL','RESERVED',500,'2026-12-12 00:00:00'),
                    ('app',1,2,'d',14,'CLP','CONSUMED',200,'2026-12-12 00:00:00'),
                    ('app',1,1,'a',15,'BRL','CONSUMED',900,'2026-12-12 00:00:00'),
                    ('app',1,2,'e',16,'BRL','CONSUMED',400,'2026-12-25 06:00:00')
                    """);
            db.update("""
                    INSERT INTO cashback_redemption_allocations VALUES
                    ('app',1,2,'a',40,8), ('app',1,2,'a',30,6), ('app',1,2,'b',10,10), ('app',1,2,'d',20,0),
                    ('app',1,1,'a',300,0)
                    """);
            db.update("""
                    INSERT INTO cashback_refund_adjustments VALUES
                    ('app',1,2,1,1,'REVERSAL',50,20), ('app',1,2,1,1,'REVERSAL',100,30),
                    ('app',1,2,11,1,'RESTORATION',100,8), ('app',1,2,11,2,'RESTORATION',100,6),
                    ('app',1,2,12,2,'RESTORATION',50,10), ('app',1,1,1,1,'REVERSAL',100,80)
                    """);

            var dashboard = dashboard(db, true);
            var snapshot = dashboard.load(SCOPE);
            assertThat(snapshot.start()).isEqualTo("2026-11-25T06:00:00");
            assertThat(snapshot.end()).isEqualTo("2026-12-25T06:00:00");
            assertThat(snapshot.used()).isEqualTo(3);
            assertThat(snapshot.creditLimit()).isEqualTo(2);
            assertThat(snapshot.metrics()).extracting(CashbackDashboard.Metrics::currency)
                    .containsExactly("ARS", "BRL", "CLP");
            var brl = snapshot.metrics().get(1);
            assertThat(brl.granted()).isEqualByComparingTo("100");
            assertThat(brl.redeemed()).isEqualByComparingTo("56");
            assertThat(brl.observed()).isEqualByComparingTo("400");
            assertThat(brl.orderCount()).isEqualTo(1);
            assertThat(brl.rate()).isEqualByComparingTo("56");
            assertThat(snapshot.metrics().get(2).rate()).isNull();
            assertThat(dashboard.load(new Installation("app", 2, 2)).creditLimit()).isNull();
            assertThat(dashboard.load(new Installation("app", 2, 2)).metrics()).hasSize(1);
            var calendarMonth = dashboard(db, false).load(SCOPE);
            assertThat(calendarMonth.metrics().get(1).granted()).isEqualByComparingTo("550");
            assertThat(calendarMonth.metrics().get(1).observed()).isEqualByComparingTo("800");
        } finally {
            source.shutdown();
        }
    }

    @Test
    void pauseIsScopedToTheCurrentGenerationAndLeavesAnEmptyDashboardUsable() {
        var source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        try {
            var db = new JdbcTemplate(source);
            createTables(db);
            db.update("INSERT INTO cashback_installations VALUES ('app',1,2,NULL,NULL)");
            var dashboard = dashboard(db, false);
            assertThat(dashboard.load(SCOPE).metrics()).isEmpty();
            assertThat(dashboard.setPaused(SCOPE, true)).isTrue();
            assertThat(dashboard.load(SCOPE).paused()).isTrue();

            db.update("UPDATE cashback_installations SET generation = 3");
            var replacement = new Installation("app", 1, 3);
            assertThat(dashboard.load(replacement).paused()).isFalse();
            assertThat(dashboard.setPaused(SCOPE, true)).isFalse();
            assertThat(dashboard.setPaused(replacement, true)).isTrue();
            assertThat(dashboard.setPaused(replacement, false)).isTrue();
            assertThat(dashboard.load(replacement).paused()).isFalse();
        } finally {
            source.shutdown();
        }
    }

    private static CashbackDashboard dashboard(JdbcTemplate db, boolean withCycle) {
        var entitlements = mock(CashbackEntitlements.class);
        var entitlement = new CashbackEntitlements.Entitlement("app", 1,
                CashbackEntitlements.State.ACTIVE, "PRO", 2L,
                Instant.parse("2026-11-25T06:00:00Z"), Instant.parse("2026-12-25T06:00:00Z"),
                false, Instant.parse("2026-11-25T06:00:00Z"), Instant.parse("2026-12-25T06:00:00Z"),
                null, null, "BILLING", 2L);
        when(entitlements.find("app", 1L)).thenReturn(withCycle ? Optional.of(entitlement) : Optional.empty());
        when(entitlements.find("app", 2L)).thenReturn(Optional.empty());
        return new CashbackDashboard(db, entitlements, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static void createTables(JdbcTemplate db) {
        db.execute("""
                CREATE TABLE cashback_installations (client_id VARCHAR(19), store_id BIGINT, generation BIGINT,
                    revoked_at TIMESTAMP, widget_paused_generation BIGINT)
                """);
        db.execute("""
                CREATE TABLE cashback_credits (client_id VARCHAR(19), store_id BIGINT, generation BIGINT, order_id BIGINT,
                    currency CHAR(3), granted_amount DECIMAL(19,4), granted_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_redemptions (client_id VARCHAR(19), store_id BIGINT, generation BIGINT,
                    reservation_id VARCHAR(64), order_id BIGINT, currency CHAR(3), state VARCHAR(16),
                    captured_amount DECIMAL(19,4), coupon_closed_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_redemption_allocations (client_id VARCHAR(19), store_id BIGINT, generation BIGINT,
                    reservation_id VARCHAR(64), amount DECIMAL(19,4), refund_accounted DECIMAL(19,4))
                """);
        db.execute("""
                CREATE TABLE cashback_refund_adjustments (client_id VARCHAR(19), store_id BIGINT, generation BIGINT,
                    refund_order_id BIGINT, credit_order_id BIGINT, kind VARCHAR(16), refunded_cash DECIMAL(19,4),
                    requested_amount DECIMAL(19,4))
                """);
    }
}
