package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Credit;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Intent;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

class NuvemshopCashbackReservationStoreTest {
    private static final String APP = "721";
    private static final long SHOP = 991;
    private static final long GENERATION = 7;
    private static final long BUYER = 80;
    private static final UUID REQUEST = UUID.fromString("df43186c-0513-451a-91bb-696e9f572828");
    private static final Key KEY = new Key(new Shop(Kind.NUVEMSHOP, APP, "991"), GENERATION, REQUEST);
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(1800);
    private static final LocalDateTime TIME = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.ofInstant(EXPIRES, ZoneOffset.UTC);
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Intent INTENT = new Intent(KEY, "80", "cart", "session", BRL, amount("100"), amount("20"));
    private static final String BALANCE = "c.remaining_amount - COALESCE";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackRules rules = mock(CashbackRules.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionStatus tx = mock(TransactionStatus.class);
    private final NuvemshopCashbackReservationStore store =
            new NuvemshopCashbackReservationStore(db, rules, APP, manager);

    @BeforeEach
    void transaction() {
        when(manager.getTransaction(any())).thenReturn(tx);
    }

    @Test
    void locksInstallationAndCreditsAndCommitsTheReservationWithItsAllocations() {
        activeInstallation();
        available(amount("20"));

        var reservation = store.prepare(INTENT, NOW).orElseThrow();
        assertThat(reservation.terms().expiresAt()).isEqualTo(EXPIRES);
        assertThat(reservation.terms().minimumBase()).isEqualByComparingTo("100");
        InOrder calls = inOrder(db, manager);
        calls.verify(manager).getTransaction(argThat(def ->
                def.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW
                        && def.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
        calls.verify(db).query(argThat(sql -> sql.contains("FROM cashback_installations") && sql.contains("FOR UPDATE")),
                anyMapper(), eq(APP), eq(SHOP));
        calls.verify(db).query(argThat(sql -> sql.contains(BALANCE) && sql.contains("FOR UPDATE")
                        && sql.contains("r.coupon_closed_at IS NULL") && sql.contains("a.credit_order_id = c.order_id")),
                anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(BUYER), eq("BRL"), eq(TIME));
        calls.verify(db).update(contains("INSERT INTO cashback_redemptions"), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()), eq(BUYER), eq("BRL"), any(byte[].class), any(byte[].class),
                eq(amount("20")), eq(amount("100")), eq(EXPIRES_AT));
        calls.verify(db).update(contains("INSERT INTO cashback_redemption_allocations"), eq(APP), eq(SHOP),
                eq(GENERATION), eq(REQUEST.toString()), eq(82L), eq(amount("20")));
        calls.verify(manager).commit(tx);
    }

    @Test
    void rollsBackIfAllocationsCannotBePersisted() {
        activeInstallation();
        available(amount("20"));
        when(db.update(contains("INSERT INTO cashback_redemption_allocations"), eq(APP), eq(SHOP), eq(GENERATION),
                eq(REQUEST.toString()), eq(82L), eq(amount("20"))))
                .thenThrow(new DataAccessResourceFailureException("interrupted"));

        assertThatThrownBy(() -> store.prepare(INTENT, NOW)).isInstanceOf(DataAccessResourceFailureException.class);
        verify(manager).rollback(tx);
        verify(manager, never()).commit(tx);
    }

    @Test
    void refusesAnInstallationFromAnotherPlatformOrAppBeforeOpeningATransaction() {
        for (var shop : List.of(new Shop(Kind.SHOPIFY, APP, "991"), new Shop(Kind.NUVEMSHOP, "722", "991"))) {
            var intent = new Intent(new Key(shop, GENERATION, REQUEST), "80", "cart", "session", BRL,
                    amount("100"), amount("20"));
            assertThat(store.prepare(intent, NOW)).isEmpty();
        }
        verifyNoInteractions(db, rules);
        verify(manager, never()).getTransaction(any());
    }

    @Test
    void refusesARevokedOrSupersededGenerationBeforeReadingCredits() {
        when(db.query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP)))
                .thenReturn(List.of(false));
        assertThat(store.prepare(INTENT, NOW)).isEmpty();
        verify(db, never()).query(contains(BALANCE), anyMapper(), any(Object[].class));
        verifyNoInteractions(rules);
    }

    @Test
    void usesTheRemainingBalanceAfterHoldsWithoutWritingAPartialAllocation() {
        activeInstallation();
        available(amount("19.99"));
        assertThat(store.prepare(INTENT, NOW)).isEmpty();
        verify(db, never()).update(contains("INSERT INTO cashback_redemptions"), any(Object[].class));
        verify(db, never()).update(contains("INSERT INTO cashback_redemption_allocations"), any(Object[].class));
    }

    private void activeInstallation() {
        when(db.query(contains("FROM cashback_installations"), anyMapper(), eq(APP), eq(SHOP)))
                .thenReturn(List.of(true));
    }

    private void available(BigDecimal balance) {
        var installation = new Installation(APP, SHOP, GENERATION);
        var settings = new CashbackRules.Settings(BRL, amount("10"), amount("50"), 0, 10, amount("20"));
        when(rules.effectiveAt(installation, NOW)).thenReturn(Optional.of(new CashbackRules.Version(
                installation, 1, NOW, CashbackRules.Policy.NET_MERCHANDISE_NO_CASHBACK, settings)));
        when(db.query(contains(BALANCE), anyMapper(), eq(APP), eq(SHOP), eq(GENERATION), eq(BUYER), eq("BRL"), eq(TIME)))
                .thenReturn(List.of(new Credit(82, balance, EXPIRES)));
    }

    private static <T> RowMapper<T> anyMapper() {
        return ArgumentMatchers.any();
    }

    private static BigDecimal amount(String value) {
        return new BigDecimal(value).setScale(2);
    }
}
