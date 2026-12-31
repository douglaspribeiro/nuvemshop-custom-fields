package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Redemption;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackRules.Policy;
import br.com.nuvemcustomfields.cashback.CashbackRules.Settings;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CashbackRulesTest {
    private static final String APP = "721";
    private static final Installation INSTALLATION = new Installation(APP, 991, 2);
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00.987654Z");
    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Settings SETTINGS = new Settings(BRL, new BigDecimal("5"), new BigDecimal("10"),
            7, 30, new BigDecimal("20"));
    private static final Amounts ORDER = new Amounts(BRL, new BigDecimal("100"), new BigDecimal("10"),
            new BigDecimal("15"), new BigDecimal("5"), Redemption.NONE_CONFIRMED);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackEarnOnRedemptionPolicy earnOnRedemption = mock(CashbackEarnOnRedemptionPolicy.class);
    private final CashbackRules rules = new CashbackRules(db, Clock.fixed(NOW.plusNanos(999), ZoneOffset.UTC), APP,
            earnOnRedemption);

    @Test
    void locksCurrentInstallationBeforeInsertingFirstImmutableVersion() {
        activeInstallation();
        var version = rules.addVersion(INSTALLATION, SETTINGS);

        assertThat(version.number()).isEqualTo(1);
        assertThat(version.effectiveFrom()).isEqualTo(NOW);
        assertThat(version.settings()).isEqualTo(SETTINGS);
        assertThat(version.policy()).isEqualTo(Policy.NET_MERCHANDISE_NO_CASHBACK);
        var writes = inOrder(db);
        writes.verify(db).query(argThat(sql -> sql.contains("revoked_at IS NULL") && sql.contains("FOR UPDATE")),
                anyMapper(), eq(APP), eq(991L), eq(2L));
        writes.verify(db).query(contains("ORDER BY version DESC LIMIT 1 FOR UPDATE"), anyMapper(),
                eq(APP), eq(991L), eq(2L));
        verifyInsert(1);
        verifyNoMoreInteractions(db);
    }

    @Test
    void appendsAfterThePreviousEffectiveDateWithoutUpdatingHistory() throws SQLException {
        activeInstallation();
        previousRevision(7, NOW.minusNanos(1000));

        assertThat(rules.addVersion(INSTALLATION, SETTINGS).number()).isEqualTo(8);
        verifyInsert(8);
    }

    @Test
    void refusesToOverwriteAnExistingEffectiveDateOrPublishInThePast() throws SQLException {
        activeInstallation();
        previousRevision(7, NOW);
        assertThatThrownBy(() -> rules.addVersion(INSTALLATION, SETTINGS)).isInstanceOf(IllegalStateException.class);
        previousRevision(7, NOW.plusSeconds(1));
        assertThatThrownBy(() -> rules.addVersion(INSTALLATION, SETTINGS)).isInstanceOf(IllegalStateException.class);
        verify(db, org.mockito.Mockito.never()).update(contains("INSERT INTO"), ArgumentMatchers.any(Object[].class));
    }

    @Test
    void rejectsStalePanelVersionWithoutOverwritingTheNewerRule() throws SQLException {
        activeInstallation();
        previousRevision(7, NOW.minusSeconds(1));
        assertThatThrownBy(() -> rules.addVersion(INSTALLATION, SETTINGS, 6L))
                .isInstanceOf(IllegalStateException.class);
        assertThat(rules.addVersion(INSTALLATION, SETTINGS, 7L).number()).isEqualTo(8);
        verifyInsert(8);
    }

    @Test
    void selectsVersionAtPaymentTimeAndKeepsTheRuleUsedForAudit() throws SQLException {
        Instant paidAt = NOW.minusSeconds(60);
        mockEffectiveRow(paidAt, 1, paidAt.minusSeconds(300), "21", 7, 30);
        mockEffectiveRow(NOW, 2, NOW, "8", 12, 16);

        var oldPayment = rules.evaluateGrant(INSTALLATION, new Snapshot(NOW, "open", "paid", paidAt), ORDER);
        var newPayment = rules.evaluateGrant(INSTALLATION, new Snapshot(NOW, "open", "paid", NOW), ORDER);

        assertThat(oldPayment.credit()).isEqualTo(new BigDecimal("18.90"));
        assertThat(oldPayment.rule().number()).isEqualTo(1);
        assertThat(oldPayment.rule().settings().waitingDays()).isEqualTo(7);
        assertThat(newPayment.credit()).isEqualTo(new BigDecimal("7.20"));
        assertThat(newPayment.rule().number()).isEqualTo(2);
        assertThat(newPayment.rule().settings().validityDays()).isEqualTo(16);
        verify(db).query(argThat(sql -> sql.contains("r.effective_from <= ?")
                        && sql.contains("ORDER BY r.effective_from DESC")
                        && sql.contains("i.generation = r.generation") && sql.contains("i.revoked_at IS NULL")),
                anyMapper(), eq(APP), eq(991L), eq(2L), eq(utc(paidAt)));
    }

    @Test
    void excludesOtherStoresAndStaleGenerationsAndYieldsZeroBeforeAnyVersion() throws SQLException {
        mockEffectiveRow(NOW, 2, NOW, "8", 12, 16);
        var snapshot = new Snapshot(NOW, "closed", "paid", NOW);
        var oldGeneration = new Installation(APP, 991, 1);
        var otherStore = new Installation(APP, 992, 2);
        assertThat(rules.evaluateGrant(oldGeneration, snapshot, ORDER).outcome()).isEqualTo(Outcome.NO_RULE);
        assertThat(rules.evaluateGrant(otherStore, snapshot, ORDER).outcome()).isEqualTo(Outcome.NO_RULE);
        assertThat(rules.evaluateGrant(INSTALLATION,
                new Snapshot(NOW, "closed", "paid", NOW.minusSeconds(900)), ORDER).credit())
                .isEqualTo(new BigDecimal("0.00"));
        assertThatThrownBy(() -> rules.addVersion(oldGeneration, SETTINGS)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cashbackPaidOrderEarnsOnlyWhenMerchantSettingAllowsAtPaymentTime() throws SQLException {
        mockEffectiveRow(NOW, 2, NOW.minusSeconds(300), "5", 7, 30);
        var paidWithCashback = new Amounts(BRL, new BigDecimal("100"), new BigDecimal("10"),
                new BigDecimal("15"), new BigDecimal("5"), Redemption.CASHBACK_USED);
        var snapshot = new Snapshot(NOW, "closed", "paid", NOW);
        when(earnOnRedemption.enabledAt(APP, 991L, NOW)).thenReturn(true, false);
        assertThat(rules.evaluateGrant(INSTALLATION, snapshot, paidWithCashback).outcome())
                .isEqualTo(Outcome.ELIGIBLE);
        assertThat(rules.evaluateGrant(INSTALLATION, snapshot, paidWithCashback).outcome())
                .isEqualTo(Outcome.CASHBACK_USED);
    }

    @Test
    void anotherAppAndUnpaidOrdersNeverUseTheRuleStore() {
        var otherApp = new Installation("722", 991, 2);
        assertThat(rules.effectiveAt(otherApp, NOW)).isEmpty();
        assertThatThrownBy(() -> rules.addVersion(otherApp, SETTINGS)).isInstanceOf(IllegalArgumentException.class);
        var pending = rules.evaluateGrant(INSTALLATION, new Snapshot(NOW, "open", "pending", null), ORDER);
        assertThat(pending.outcome()).isEqualTo(Outcome.NOT_PAID);
        assertThat(pending.credit()).isEqualTo(new BigDecimal("0.00"));
        verifyNoInteractions(db);
    }

    private void activeInstallation() {
        when(db.query(contains("SELECT generation FROM cashback_installations"), anyMapper(),
                eq(APP), eq(991L), eq(2L))).thenReturn(List.of(2L));
    }

    private void previousRevision(long number, Instant effectiveFrom) throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("version")).thenReturn(number);
        when(row.getObject("effective_from", LocalDateTime.class)).thenReturn(utc(effectiveFrom));
        when(db.query(contains("SELECT version, effective_from"), anyMapper(), eq(APP), eq(991L), eq(2L)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
    }

    private void mockEffectiveRow(Instant at, long version, Instant effectiveFrom, String earn, int wait, int validity)
            throws SQLException {
        var row = mock(ResultSet.class);
        when(row.getLong("version")).thenReturn(version);
        when(row.getObject("effective_from", LocalDateTime.class)).thenReturn(utc(effectiveFrom));
        when(row.getString("policy")).thenReturn(Policy.NET_MERCHANDISE_NO_CASHBACK.name());
        when(row.getString("currency")).thenReturn("BRL");
        when(row.getBigDecimal("earn_percent")).thenReturn(new BigDecimal(earn));
        when(row.getBigDecimal("minimum_products")).thenReturn(SETTINGS.minimumProducts());
        when(row.getInt("waiting_days")).thenReturn(wait);
        when(row.getInt("validity_days")).thenReturn(validity);
        when(row.getBigDecimal("redemption_cap_percent")).thenReturn(SETTINGS.redemptionCapPercent());
        when(db.query(contains("JOIN cashback_installations"), anyMapper(), eq(APP), eq(991L), eq(2L), eq(utc(at))))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
    }

    private void verifyInsert(long version) {
        verify(db).update(contains("INSERT INTO cashback_rule_versions"), eq(APP), eq(991L), eq(2L),
                eq(version), eq(utc(NOW)), eq(Policy.NET_MERCHANDISE_NO_CASHBACK.name()), eq("BRL"),
                eq(SETTINGS.earnPercent()), eq(SETTINGS.minimumProducts()), eq(7), eq(30),
                eq(SETTINGS.redemptionCapPercent()));
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private static <T> RowMapper<T> anyMapper() {
        return ArgumentMatchers.any();
    }
}
