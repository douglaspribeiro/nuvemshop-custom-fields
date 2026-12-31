package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import java.net.URI;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;

class CashbackOAuthTest {
    private static final String CLIENT_ID = "721";
    private static final URI ORIGIN = URI.create("https://cashback.test");
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private static final String LOCK = "SELECT id FROM cashback_oauth_lock WHERE id = 1 FOR UPDATE";
    private static final String CLAIM = "DELETE FROM cashback_oauth_attempts WHERE attempt_key = ? AND expires_at > ?";
    private static final String TOKEN_URL = "https://www.nuvemshop.com.br/apps/authorize/token";

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackTokenEncryption encryption = mock(CashbackTokenEncryption.class);
    private final CashbackEntitlements entitlements = mock(CashbackEntitlements.class);
    private final RestClient.Builder client = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    private final CashbackOAuth oauth = build(ORIGIN);

    @Test
    void generatesOfficialBrazilLinkAndBindsShortLivedAttemptToBrowser() {
        var attempt = oauth.begin();

        String state = attempt.authorization().getQuery().substring("state=".length());
        assertThat(attempt.authorization().toString())
                .matches("https://www.nuvemshop.com.br/apps/721/authorize\\?state=[A-Za-z0-9_-]{43}");
        assertThat(attempt.browserNonce()).matches("[A-Za-z0-9_-]{43}").isNotEqualTo(state);
        var key = ArgumentCaptor.forClass(byte[].class);
        verify(db).update("DELETE FROM cashback_oauth_attempts WHERE expires_at <= ?", Timestamp.from(NOW));
        verify(db).update(eq("INSERT INTO cashback_oauth_attempts (attempt_key, expires_at) VALUES (?, ?)"),
                key.capture(), eq(Timestamp.from(NOW.plus(CashbackOAuth.ATTEMPT_LIFETIME))));
        when(db.update(eq(CLAIM), eq(key.getValue()), eq(Timestamp.from(NOW)))).thenReturn(1, 0);
        assertThat(oauth.claim(state, "a".repeat(43))).isFalse();
        assertThat(oauth.claim(state, attempt.browserNonce())).isTrue();
        assertThat(oauth.claim(state, attempt.browserNonce())).isFalse();
    }

    @Test
    void refusesMalformedOrMissingStateAndBrowser() {
        assertThat(oauth.claim("short", "a".repeat(43))).isFalse();
        assertThat(oauth.claim("a".repeat(43), null)).isFalse();
        assertThat(oauth.claim(null, "a".repeat(43))).isFalse();
        verifyNoInteractions(db);
    }

    @Test
    void refusesExpiredOrAlreadyClaimedAttempt() {
        when(db.update(eq(CLAIM), any(byte[].class), eq(Timestamp.from(NOW)))).thenReturn(0);
        assertThat(oauth.claim("a".repeat(43), "b".repeat(43))).isFalse();
        verify(db).update(eq(CLAIM), any(byte[].class), eq(Timestamp.from(NOW)));
    }

    @Test
    void acceptsOnlyConfiguredHttpsOrigin() {
        assertThat(oauth.matchesOrigin(true, "cashback.test", 443)).isTrue();
        assertThat(oauth.matchesOrigin(false, "cashback.test", 80)).isFalse();
        assertThat(oauth.matchesOrigin(true, "other.test", 443)).isFalse();
        assertThat(oauth.matchesOrigin(true, "cashback.test", 8443)).isFalse();
        assertThat(build(URI.create("HTTPS://Cashback.Test:443/")).webhookUrl("route"))
                .isEqualTo("https://cashback.test/cashback/webhooks/orders/route");
        assertThatThrownBy(() -> build(URI.create("http://cashback.test")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> build(URI.create("https://cashback.test/callback")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"111", "222", "333"})
    void refusesToUseTheIdOfAnExistingApp(String clientId) {
        var primary = mock(NuvemshopProperties.class);
        when(primary.clientId()).thenReturn("111");

        assertThatThrownBy(() -> new CashbackOAuthConfiguration().cashbackOAuth(db, client, primary,
                entitlements, "222", "333", clientId, "synthetic-secret", ORIGIN, "not-used", ""))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ID de app próprio");
        verifyNoInteractions(db);
    }

    @Test
    void registersAndReinstallsOnlyTheMatchingAppAndStoreWithProtectedTokens() {
        expectToken("first-code", 991L, "new-token", "read_products, read_orders");
        expectToken("repeat-code", 991L, "replacement-token", "read_orders,read_products");
        expectToken("other-code", 992L, "other-token", "read_orders,read_products");
        when(encryption.encrypt(CLIENT_ID, 991L, "new-token")).thenReturn("first-ciphertext");
        when(encryption.encrypt(CLIENT_ID, 991L, "replacement-token")).thenReturn("second-ciphertext");
        when(encryption.encrypt(CLIENT_ID, 992L, "other-token")).thenReturn("other-ciphertext");

        when(db.queryForObject(contains("SELECT generation FROM cashback_installations"),
                eq(Long.class), eq(CLIENT_ID), eq(991L))).thenReturn(1L, 2L);
        when(db.queryForObject(contains("SELECT generation FROM cashback_installations"),
                eq(Long.class), eq(CLIENT_ID), eq(992L))).thenReturn(1L);

        assertThat(oauth.install("first-code")).isEqualTo(new CashbackOAuth.Installation(CLIENT_ID, 991, 1));
        assertThat(oauth.install("repeat-code")).isEqualTo(new CashbackOAuth.Installation(CLIENT_ID, 991, 2));
        assertThat(oauth.install("other-code")).isEqualTo(new CashbackOAuth.Installation(CLIENT_ID, 992, 1));

        var inOrder = inOrder(db);
        inOrder.verify(db).queryForObject(LOCK, Integer.class);
        UUID initialRoute = verifyWrite(inOrder, 991L, "first-ciphertext");
        verifyGenerationRead(inOrder, 991L);
        inOrder.verify(db).queryForObject(LOCK, Integer.class);
        UUID replacementRoute = verifyWrite(inOrder, 991L, "second-ciphertext");
        verifyGenerationRead(inOrder, 991L);
        inOrder.verify(db).queryForObject(LOCK, Integer.class);
        UUID otherStoreRoute = verifyWrite(inOrder, 992L, "other-ciphertext");
        verifyGenerationRead(inOrder, 992L);
        assertThat(java.util.List.of(initialRoute, replacementRoute, otherStoreRoute)).doesNotHaveDuplicates();
        verifyNoMoreInteractions(db);
        server.verify();
    }

    private void verifyGenerationRead(InOrder order, long store) {
        order.verify(db).queryForObject(contains("SELECT generation FROM cashback_installations"),
                eq(Long.class), eq(CLIENT_ID), eq(store));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"access_token\":\"provider-token\",\"scope\":\"read_orders,read_products\"}",
            "{\"access_token\":\"provider-token\",\"user_id\":\"991\"}",
            "{\"access_token\":\"provider-token\",\"scope\":\"read_orders\",\"user_id\":\"991\"}",
            "{\"access_token\":\"provider-token\",\"scope\":\"read_orders,read_products,write_orders\",\"user_id\":\"991\"}",
            "{\"scope\":\"read_orders,read_products\",\"user_id\":\"991\"}",
            "{\"access_token\":\"provider-token\",\"scope\":\"read_orders,read_products\",\"user_id\":0}",
            "not-json"
    })
    void rejectsIncompleteOrUnexpectedProviderRepliesWithoutWriting(String body) {
        expectExchange("test-code").andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> oauth.install("test-code")).isInstanceOf(CashbackOAuth.ExchangeFailed.class);
        verify(db).queryForObject(LOCK, Integer.class);
        verifyNoMoreInteractions(db);
        verifyNoInteractions(encryption);
        server.verify();
    }

    @Test
    void discardsProviderErrorBodies() {
        expectExchange("test-code").andRespond(withStatus(HttpStatus.BAD_REQUEST).body("provider secret details"));

        assertThatThrownBy(() -> oauth.install("test-code")).isInstanceOf(CashbackOAuth.ExchangeFailed.class)
                .hasNoCause().hasMessage(null);
        verify(db).queryForObject(LOCK, Integer.class);
        verifyNoMoreInteractions(db);
        server.verify();
    }

    @Test
    void refusesTokenEndpointRedirect() {
        expectExchange("test-code").andRespond(withStatus(HttpStatus.SEE_OTHER)
                .location(URI.create("https://different-host.test")));

        assertThatThrownBy(() -> oauth.install("test-code")).isInstanceOf(CashbackOAuth.ExchangeFailed.class);
        verify(db).queryForObject(LOCK, Integer.class);
        verifyNoMoreInteractions(db);
        server.verify();
    }

    private CashbackOAuth build(URI origin) {
        return new CashbackOAuth(db, client.build(), Clock.fixed(NOW, ZoneOffset.UTC), new SecureRandom(),
                CLIENT_ID, "cashback-secret", origin, "read_orders,read_products", encryption, entitlements);
    }

    private ResponseActions expectExchange(String code) {
        return server.expect(requestTo(TOKEN_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"client_id":"721","client_secret":"cashback-secret","grant_type":"authorization_code","code":"%s"}
                        """.formatted(code)));
    }

    private void expectToken(String code, long store, String token, String scopes) {
        expectExchange(code).andRespond(withSuccess("""
                {"access_token":"%s","scope":"%s","user_id":"%d"}
                """.formatted(token, scopes, store), MediaType.APPLICATION_JSON));
    }

    private UUID verifyWrite(InOrder order, long store, String token) {
        var route = ArgumentCaptor.forClass(String.class);
        order.verify(db).update(startsWith("INSERT INTO cashback_installations"),
                eq(CLIENT_ID), eq(store), eq(token), eq("read_orders,read_products"), eq(Timestamp.from(NOW)),
                route.capture(), eq(token), eq("read_orders,read_products"), eq(Timestamp.from(NOW)), route.capture());
        assertThat(route.getAllValues()).containsExactly(route.getValue(), route.getValue());
        order.verify(db).update(startsWith("INSERT INTO cashback_webhook_provisions"),
                eq(ORIGIN + "/cashback/webhooks/orders/" + route.getValue()), eq(CLIENT_ID), eq(store));
        return UUID.fromString(route.getValue());
    }
}
