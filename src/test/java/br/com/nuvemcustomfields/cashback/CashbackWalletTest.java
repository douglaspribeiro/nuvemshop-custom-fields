package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class CashbackWalletTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-22T12:00");
    private static final Installation SCOPE = new Installation("app", 1, 2);
    private static final MerchantOperator ANA = new MerchantOperator(SCOPE, "accounts:ana");
    private static final MerchantOperator LUIS = new MerchantOperator(SCOPE, "accounts:luis");
    private final CashbackPanelAccess access = mock(CashbackPanelAccess.class);
    private EmbeddedDatabase source;
    private JdbcTemplate db;
    private CashbackWallet wallet;

    @BeforeEach
    void setup() {
        source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        db = new JdbcTemplate(source);
        wallet = new CashbackWallet(db, Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC), access);
        db.execute("""
                CREATE TABLE cashback_installations (
                    client_id VARCHAR, store_id BIGINT, generation BIGINT, revoked_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_credits (
                    client_id VARCHAR, store_id BIGINT, generation BIGINT, order_id BIGINT, customer_id BIGINT,
                    customer_email VARCHAR, currency VARCHAR, state VARCHAR, remaining_amount DECIMAL(19,4),
                    manual_delta DECIMAL(19,4), granted_amount DECIMAL(19,4), expires_at TIMESTAMP, paid_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_redemptions (
                    client_id VARCHAR, store_id BIGINT, generation BIGINT, customer_id BIGINT, order_id BIGINT,
                    reservation_id VARCHAR, currency VARCHAR, state VARCHAR, checkout_cart VARCHAR, coupon_closed_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_redemption_allocations (
                   client_id VARCHAR, store_id BIGINT, generation BIGINT, reservation_id VARCHAR, credit_order_id BIGINT,
                   amount DECIMAL(19,4), refund_accounted DECIMAL(19,4))
                """);
        db.execute("""
                CREATE TABLE cashback_manual_adjustments (
                    client_id VARCHAR, store_id BIGINT, generation BIGINT, request_ref VARCHAR, credit_order_id BIGINT,
                    merchant_actor VARCHAR, reason VARCHAR, currency VARCHAR, amount DECIMAL(19,4), recorded_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_credit_movements (
                    client_id VARCHAR, store_id BIGINT, order_id BIGINT, kind VARCHAR, source_ref VARCHAR,
                    currency VARCHAR, amount DECIMAL(19,4), recorded_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE cashback_refund_adjustments (
                    client_id VARCHAR, store_id BIGINT, generation BIGINT, credit_order_id BIGINT, kind VARCHAR,
                    requested_amount DECIMAL(19,4))
                """);
        db.update("INSERT INTO cashback_installations VALUES ('app', 1, 2, NULL), ('app', 2, 2, NULL)");
        credit(1, 2, 10, 8, "buyer@example.com", "AVAILABLE", "70", NOW.plusDays(2));
        credit(1, 2, 11, 8, null, "PENDING", "20", NOW.plusDays(4));
        credit(1, 2, 12, 8, null, "AVAILABLE", "100", NOW);
        credit(1, 1, 13, 8, "buyer@example.com", "AVAILABLE", "100", NOW.plusDays(1));
        credit(2, 2, 14, 9, "buyer@example.com", "AVAILABLE", "100", NOW.plusDays(1));
        db.update("""
                INSERT INTO cashback_redemptions VALUES
                ('app', 1, 2, 8, 30, 'a', 'BRL', 'INVALIDATED','cart',NULL),
                ('app', 1, 2, 8, 31, 'b', 'BRL', 'CONSUMED','cart',NULL),
                ('app', 1, 1, 8, 31, 'b', 'BRL', 'CONSUMED','cart',NULL)
                """);
        db.update("""
                INSERT INTO cashback_redemption_allocations VALUES
                ('app', 1, 2, 'a', 10, 25, 0), ('app', 1, 2, 'b', 10, 30, 5), ('app', 1, 1, 'b', 10, 40, 0)
                """);
    }

    @AfterEach
    void closeDatabase() {
        source.shutdown();
    }

    @Test
    void findsSameWalletByExactEmailGrantOrderOrConsumedOrder() {
        var balances = wallet.search(SCOPE, " BUYER@example.com ");
        assertThat(balances).isEqualTo(wallet.search(SCOPE, "11")).isEqualTo(wallet.search(SCOPE, "31"));
        assertThat(balances).singleElement().satisfies(balance -> {
            assertThat(balance.available()).isEqualByComparingTo("45");
            assertThat(balance.pending()).isEqualByComparingTo("20");
            assertThat(balance.redeemed()).isEqualByComparingTo("25");
            assertThat(balance.nextExpiration()).isEqualTo(NOW.plusDays(2));
        });
        assertThat(wallet.search(SCOPE, "14")).isEmpty();
        assertThat(wallet.search(SCOPE, "13")).isEmpty();
        assertThat(wallet.search(SCOPE, "other@example.com")).isEmpty();
        credit(1, 2, 15, 9, "buyer@example.com", "AVAILABLE", "10", NOW.plusDays(1));
        assertThatThrownBy(() -> wallet.search(SCOPE, "buyer@example.com")).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE cashback_installations SET revoked_at = ? WHERE store_id = 1", NOW);
        assertThat(wallet.search(SCOPE, "11")).isEmpty();
    }

    @Test
    void recordsSignedAdjustmentOnceAndProtectsCouponReservation() {
        when(access.canAdjust(SCOPE)).thenReturn(true);
        var ref = UUID.randomUUID();
        wallet.adjust(SCOPE, ANA, 10, ref, amount("-10"), " Correção ");
        wallet.adjust(SCOPE, ANA, 10, ref, amount("-10.00"), "Correção");
        var originalAudit = db.queryForMap("SELECT * FROM cashback_manual_adjustments");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM cashback_credit_movements", Integer.class)).isEqualTo(1);
        assertThat(db.queryForMap("SELECT merchant_actor, reason FROM cashback_manual_adjustments").values())
                .containsExactly(ANA.getName(), "Correção");
        assertThat(db.queryForObject("SELECT recorded_at FROM cashback_manual_adjustments", LocalDateTime.class))
                .isEqualTo(NOW);
        assertThat(db.queryForObject("SELECT amount FROM cashback_manual_adjustments", BigDecimal.class))
                .isEqualByComparingTo("-10");
        assertThatThrownBy(() -> wallet.adjust(SCOPE, ANA, 10, ref, amount("-11"), "Correção"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.adjust(SCOPE, ANA, 10, UUID.randomUUID(), amount("-36"), "Correção"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.adjust(SCOPE, ANA, 10, UUID.randomUUID(), amount("11"), "Correção"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.adjust(SCOPE, LUIS, 10, ref, amount("-10"), "Correção"))
                .isInstanceOf(IllegalArgumentException.class);
        wallet.adjust(SCOPE, LUIS, 10, UUID.randomUUID(), amount("5"), "Reposição parcial");
        assertThat(db.queryForList("SELECT merchant_actor FROM cashback_manual_adjustments ORDER BY merchant_actor",
                String.class)).containsExactly(ANA.getName(), LUIS.getName());
        assertThat(db.queryForMap("SELECT * FROM cashback_manual_adjustments WHERE merchant_actor = ?", ANA.getName()))
                .isEqualTo(originalAudit);
        assertThat(wallet.search(SCOPE, "10").getFirst().available()).isEqualByComparingTo("40");
    }

    @Test
    void deniesForeignActorOtherGenerationExpiredCreditAndMissingJustification() {
        var ref = UUID.randomUUID();
        assertThatThrownBy(() -> wallet.adjust(SCOPE, ANA, 10, ref, amount("-1"), "Correção"))
                .isInstanceOf(SecurityException.class);
        when(access.canAdjust(SCOPE)).thenReturn(true);
        var foreign = new MerchantOperator(new Installation("app", 2, 2), ANA.getName());
        assertThatThrownBy(() -> wallet.adjust(SCOPE, foreign, 10, ref, amount("-1"), "Correção"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> wallet.adjust(SCOPE, null, 10, ref, amount("-1"), "Correção"))
                .isInstanceOf(SecurityException.class);
        for (long order : new long[]{12, 13, 14}) {
            assertThatThrownBy(() -> wallet.adjust(SCOPE, ANA, order, ref, amount("-1"), "Correção"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> wallet.adjust(SCOPE, ANA, 10, ref, amount("-1"), " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM cashback_manual_adjustments", Integer.class)).isZero();
    }

    private void credit(long store, long generation, long order, long buyer, String email, String state,
                        String amount, LocalDateTime expires) {
        db.update("INSERT INTO cashback_credits VALUES ('app', ?, ?, ?, ?, ?, 'BRL', ?, ?, 0, 100, ?, ?)",
                store, generation, order, buyer, email, state, amount(amount), expires, NOW.minusDays(2));
    }

    private static BigDecimal amount(String value) {
        return new BigDecimal(value);
    }
}
