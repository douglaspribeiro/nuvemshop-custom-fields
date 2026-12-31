package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.ALLOWED;
import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.DENIED;
import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.PAYWALL;
import static br.com.nuvemcustomfields.cashback.CashbackPanelAccess.Decision.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final CashbackEntitlements entitlements = mock(CashbackEntitlements.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CashbackOAuth> provider = mock(ObjectProvider.class);

    @Test
    void paidPrimaryPlanDoesNotOpenCashbackWithoutInstallationAndEntitlement() {
        var session = merchant(991L);
        session.setAttribute("plan", PlanType.PREMIUM_ULTRA);
        when(provider.getIfAvailable()).thenReturn(oauth);
        when(oauth.clientId()).thenReturn("721");
        installed(991L, 2L);
        when(entitlements.allows("721", 991L, NOW)).thenReturn(false);
        // Instalada sem entitlement: paywall, não acesso pelo plano principal.
        assertThat(access(true).check(session)).isEqualTo(PAYWALL);
        assertThat(access(false).check(session)).isEqualTo(DENIED);
    }

    @Test
    void requiresTheCashbackAppInstalled() {
        when(provider.getIfAvailable()).thenReturn(null);
        assertThat(access(true).check(merchant(991L))).isEqualTo(DENIED);
        verifyNoInteractions(db, entitlements);
    }

    @Test
    void evaluatesCurrentInstallationAndEntitlementOnEveryAccess() {
        when(provider.getIfAvailable()).thenReturn(oauth);
        when(oauth.clientId()).thenReturn("721");
        when(db.query(contains("FROM cashback_installations"), mapper(), eq("721"), eq(991L)))
                .thenReturn(List.of(new CashbackOAuth.Installation("721", 991L, 2L)))
                .thenReturn(List.of(new CashbackOAuth.Installation("721", 991L, 3L)))
                .thenReturn(List.of())
                .thenThrow(new DataAccessResourceFailureException("simulated"));
        when(entitlements.allows("721", 991L, NOW)).thenReturn(true, false);
        var access = access(true);
        var session = merchant(991L);
        assertThat(access.check(session)).isEqualTo(ALLOWED);
        // Reinstalação (geração 3) não derruba: quem decide é o entitlement.
        assertThat(access.check(session)).isEqualTo(PAYWALL);
        assertThat(access.check(session)).isEqualTo(DENIED);
        assertThat(access.check(session)).isEqualTo(UNAVAILABLE);
    }

    @Test
    void deniesAnonymousOperatorAndStandaloneSessionsEvenWithTheSameStoreNumber() {
        var access = access(true);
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
        verifyNoInteractions(db, provider, entitlements);
    }

    @Test
    void independentSessionRequiresTheSameAppAndCurrentGeneration() {
        when(provider.getIfAvailable()).thenReturn(oauth);
        when(oauth.clientId()).thenReturn("721");
        installed(991L, 2L);
        when(entitlements.allows("721", 991L, NOW)).thenReturn(true);
        var access = access(true);
        var session = merchant(991L);
        assertThat(access.checkOwnSession(session)).isEqualTo(DENIED);
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, new CashbackOAuth.Installation("722", 991L, 2L));
        assertThat(access.checkOwnSession(session)).isEqualTo(DENIED);
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, new CashbackOAuth.Installation("721", 991L, 1L));
        assertThat(access.checkOwnSession(session)).isEqualTo(DENIED);
        session.setAttribute(CashbackPanelAccess.SESSION_KEY, new CashbackOAuth.Installation("721", 991L, 2L));
        assertThat(access.checkOwnSession(session)).isEqualTo(ALLOWED);
    }

    @Test
    void panelPropertiesNoLongerCarrySyntheticSubscriptions() {
        var source = new MapConfigurationPropertySource(Map.of(
                "cashback.panel.enabled", "true",
                "cashback.panel.test-subscriptions.991.client-id", "721",
                "cashback.panel.test-subscriptions.991.generation", "2",
                "cashback.panel.test-subscriptions.991.valid-until", NOW.plusSeconds(60).toString()));
        var settings = new Binder(source).bind("cashback.panel", CashbackPanelProperties.class).get();
        assertThat(settings.enabled()).isTrue();
        assertThat(settings.operators()).isEmpty();
    }

    static MockHttpSession merchant(long id) {
        var session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, id);
        return session;
    }

    private void installed(long storeId, long generation) {
        when(db.query(contains("FROM cashback_installations"), mapper(), eq("721"), eq(storeId)))
                .thenReturn(List.of(new CashbackOAuth.Installation("721", storeId, generation)));
    }

    private CashbackPanelAccess access(boolean enabled) {
        return new CashbackPanelAccess(db, provider, new CashbackPanelProperties(enabled),
                entitlements, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static RowMapper<Object> mapper() {
        return any();
    }
}
