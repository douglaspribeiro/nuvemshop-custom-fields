package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPanelProperties.OperatorCredential;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.util.Optional;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.MockHttpSession;

class CashbackOperatorSessionTest {
    static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Installation SCOPE = new Installation("721", 991, 2);

    @Test
    void productionPropertyShapeBindsNamedCredentialsAndEnablesTheLoginForm() {
        String prefix = "cashback.panel.operators.991.credentials.ana.";
        var source = new MapConfigurationPropertySource(Map.of(
                "cashback.panel.enabled", "true",
                prefix + "digest", credential("ana", NOW.plusSeconds(3600)).digest(),
                prefix + "valid-until", NOW.plusSeconds(3600).toString()));
        var properties = new Binder(source).bind("cashback.panel", CashbackPanelProperties.class).get();
        var sessions = new CashbackOperatorSession(properties, entitlementsAt(NOW),
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(sessions.configured(SCOPE)).isTrue();
        assertThat(sessions.authenticate(new MockHttpSession(), SCOPE, "ana", key("ana"))).isTrue();
    }

    @Test
    void bindsCredentialAndSessionToTheInstallationAndGeneration() {
        var sessions = sessionsAt(NOW);
        var session = new MockHttpSession();
        assertThat(sessions.authorization(session, SCOPE)).isNull();
        assertThat(sessions.authenticate(session, SCOPE, "ana", key("luis"))).isFalse();
        assertThat(sessions.authenticate(session, SCOPE, "ana", key("ana"))).isTrue();
        assertThat(sessions.authorization(session, SCOPE).operator().getName()).isEqualTo("cashback:ana");

        for (var foreign : new Installation[]{new Installation("721", 992, 2),
                new Installation("721", 991, 1), new Installation("other", 991, 2)}) {
            assertThat(sessions.authenticate(session, foreign, "ana", key("ana"))).isFalse();
            assertThat(sessions.authorization(session, foreign)).isNull();
        }
        assertThat(sessions.authorization(session, SCOPE)).isNull();
    }

    @Test
    void expiresGrantsAndDeniesRotatedOrExpiredCredentials() {
        var session = new MockHttpSession();
        var sessions = sessionsAt(NOW);
        assertThat(sessions.authenticate(session, SCOPE, "ana", key("ana"))).isTrue();
        assertThat(sessionsAt(NOW.plusSeconds(899)).authorization(session, SCOPE)).isNotNull();
        assertThat(sessionsAt(NOW.plusSeconds(900)).authorization(session, SCOPE)).isNull();

        assertThat(sessions.authenticate(session, SCOPE, "ana", key("ana"))).isTrue();
        var rotated = create(NOW, Map.of("ana", credential("luis", NOW.plusSeconds(3600))));
        assertThat(rotated.authorization(session, SCOPE)).isNull();
        var expires = create(NOW, Map.of("ana", credential("ana", NOW.plusSeconds(10))));
        assertThat(expires.authenticate(session, SCOPE, "ana", key("ana"))).isTrue();
        var expired = create(NOW.plusSeconds(10), Map.of("ana", credential("ana", NOW.plusSeconds(10))));
        assertThat(expired.authorization(session, SCOPE)).isNull();
        assertThat(expired.authenticate(session, SCOPE, "ana", key("ana"))).isFalse();
    }

    @Test
    void limitsAttemptsPerSessionAndResetsAfterTheWindow() {
        var sessions = sessionsAt(NOW);
        var session = new MockHttpSession();
        for (int index = 0; index < 5; index++) {
            assertThat(sessions.authenticate(session, SCOPE, "unknown", key("ana"))).isFalse();
        }
        assertThat(sessions.authenticate(session, SCOPE, "ana", key("ana"))).isFalse();
        assertThat(sessionsAt(NOW.plusSeconds(60)).authenticate(session, SCOPE, "ana", key("ana"))).isTrue();
    }

    static CashbackOperatorSession sessionsAt(Instant now) {
        return create(now, Map.of("ana", credential("ana", NOW.plusSeconds(3600)),
                "luis", credential("luis", NOW.plusSeconds(3600))));
    }

    static String key(String account) {
        // Deterministic fixtures. Provisioning uses randomly generated keys.
        return (account.equals("ana") ? "A" : "B").repeat(43);
    }

    private static OperatorCredential credential(String account, Instant validUntil) {
        try {
            var bytes = MessageDigest.getInstance("SHA-256").digest(key(account).getBytes(StandardCharsets.US_ASCII));
            return new OperatorCredential(HexFormat.of().formatHex(bytes), validUntil);
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    private static CashbackOperatorSession create(Instant now, Map<String, OperatorCredential> credentials) {
        var operators = new CashbackPanelProperties.StoreOperators(credentials);
        return new CashbackOperatorSession(new CashbackPanelProperties(true, Map.of(991L, operators)),
                entitlementsAt(now), Clock.fixed(now, ZoneOffset.UTC));
    }

    // Entitlement ativo com ajustes habilitados, só para a geração vigente.
    private static CashbackEntitlements entitlementsAt(Instant now) {
        var entitlements = mock(CashbackEntitlements.class);
        when(entitlements.isCurrentInstallation(SCOPE)).thenReturn(true);
        var entitlement = new CashbackEntitlements.Entitlement("721", 991,
                CashbackEntitlements.State.COURTESY, null, null, null, null, true,
                NOW.minusSeconds(3600), NOW.plusSeconds(7200), null, null, "MANUAL_COURTESY", 2L);
        when(entitlements.activeAt("721", 991L, now)).thenReturn(Optional.of(entitlement));
        return entitlements;
    }
}
