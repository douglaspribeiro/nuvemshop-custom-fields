package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.ALLOWED;
import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.DENIED;
import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackPanelProperties.TestSubscription;
import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.restock.RestockAccess;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpSession;

class CashbackPanelAccessTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final TestSubscription ACTIVE = new TestSubscription("721", 2L, NOW.plusSeconds(60));
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CashbackOAuth> provider = mock(ObjectProvider.class);

    @Test
    void paidPrimaryPlanOrAccessToAnotherAppCannotOpenCashback() {
        var session = merchant(991L);
        session.setAttribute("plan", PlanType.PREMIUM_ULTRA);
        assertThat(access(true, Map.of()).check(session)).isEqualTo(DENIED);
        assertThat(access(false, Map.of(991L, ACTIVE)).check(session)).isEqualTo(DENIED);
        assertThat(access(true, Map.of(991L, ACTIVE)).check(merchant(992L))).isEqualTo(DENIED);
        verifyNoInteractions(db, provider);
    }

    @Test
    void requiresTheCashbackAppAndUnexpiredSubscription() {
        when(provider.getIfAvailable()).thenReturn(oauth);
        when(oauth.clientId()).thenReturn("721");
        assertThat(access(true, Map.of(991L, new TestSubscription("721", 2L, NOW)))
                .check(merchant(991L))).isEqualTo(DENIED);
        assertThat(access(true, Map.of(991L, new TestSubscription("722", 2L, NOW.plusSeconds(60))))
                .check(merchant(991L))).isEqualTo(DENIED);
        when(provider.getIfAvailable()).thenReturn(null);
        assertThat(access(true, Map.of(991L, ACTIVE)).check(merchant(991L))).isEqualTo(DENIED);
        verifyNoInteractions(db);
    }

    @Test
    void evaluatesTheCurrentScopedInstallationOnEveryAccess() {
        when(provider.getIfAvailable()).thenReturn(oauth);
        when(oauth.clientId()).thenReturn("721");
        when(db.query(contains("store_id = ? AND generation = ? AND revoked_at IS NULL"), mapper(),
                eq("721"), eq(991L), eq(2L)))
                .thenReturn(List.of(true))
                .thenReturn(List.of())
                .thenReturn(List.of(false))
                .thenThrow(new DataAccessResourceFailureException("simulated"));
        var access = access(true, Map.of(991L, ACTIVE));
        var session = merchant(991L);
        assertThat(access.check(session)).isEqualTo(ALLOWED);
        assertThat(access.check(session)).isEqualTo(DENIED);
        assertThat(access.check(session)).isEqualTo(DENIED);
        assertThat(access.check(session)).isEqualTo(UNAVAILABLE);
    }

    @Test
    void deniesAnonymousOperatorAndStandaloneSessionsEvenWithTheSameStoreNumber() {
        var access = access(true, Map.of(991L, ACTIVE));
        assertThat(access.check(null)).isEqualTo(DENIED);
        var operator = merchant(991L);
        operator.setAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY, true);
        assertThat(access.check(operator)).isEqualTo(DENIED);
        var restock = merchant(991L);
        restock.setAttribute(RestockAccess.SESSION, 991L);
        assertThat(access.check(restock)).isEqualTo(DENIED);
        var complements = merchant(991L);
        complements.setAttribute(ComplementInstallations.SESSION_KEY, 991L);
        assertThat(access.check(complements)).isEqualTo(DENIED);
        verifyNoInteractions(db, provider);
    }

    @Test
    void independentSessionRequiresTheSameAppAndGenerationAndCannotBorrowAnIdentity() {
        when(provider.getIfAvailable()).thenReturn(oauth);
        when(oauth.clientId()).thenReturn("721");
        var access = access(true, Map.of(991L, ACTIVE));
        var session = merchant(991L);
        assertThat(access.checkOwnSession(session)).isEqualTo(DENIED);
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, new CashbackOAuth.Installation("722", 991L, 2L));
        assertThat(access.checkOwnSession(session)).isEqualTo(DENIED);
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, new CashbackOAuth.Installation("721", 991L, 1L));
        assertThat(access.checkOwnSession(session)).isEqualTo(DENIED);
        verifyNoInteractions(db);
    }

    @Test
    void bindsExplicitTestSubscriptionsByStore() {
        var source = new MapConfigurationPropertySource(Map.of(
                "cashback.panel.enabled", "true",
                "cashback.panel.test-subscriptions.991.client-id", "721",
                "cashback.panel.test-subscriptions.991.generation", "2",
                "cashback.panel.test-subscriptions.991.valid-until", ACTIVE.validUntil().toString()));
        var settings = new Binder(source).bind("cashback.panel", CashbackPanelProperties.class).get();
        assertThat(settings.enabled()).isTrue();
        assertThat(settings.testSubscriptions()).containsExactlyEntriesOf(Map.of(991L, ACTIVE));
    }

    static MockHttpSession merchant(long id) {
        var session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, id);
        return session;
    }

    private CashbackPanelAccess access(boolean enabled, Map<Long, TestSubscription> subscriptions) {
        return new CashbackPanelAccess(db, provider, new CashbackPanelProperties(enabled, subscriptions),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static RowMapper<Object> mapper() {
        return any();
    }
}
