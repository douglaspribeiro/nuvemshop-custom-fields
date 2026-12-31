package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.dto.NuvemshopTokenResponse;
import br.com.nuvemcustomfields.service.WebhookSecurityService;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.Serializable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

public class CashbackOAuth {
    static final Duration ATTEMPT_LIFETIME = Duration.ofMinutes(5);
    static final String ORDER_WEBHOOK_PATH = "/cashback/webhooks/orders/";
    private static final String AUTHORIZE_URL = "https://www.nuvemshop.com.br/apps/{appId}/authorize";
    private static final String TOKEN_URL = "https://www.nuvemshop.com.br/apps/authorize/token";
    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final JdbcTemplate db;
    private final RestClient client;
    private final Clock clock;
    private final SecureRandom random;
    private final String clientId;
    private final String secret;
    private final URI origin;
    private final Set<String> expectedScopes;
    private final CashbackTokenEncryption encryption;
    private final CashbackEntitlements entitlements;

    CashbackOAuth(JdbcTemplate db, RestClient client, Clock clock, SecureRandom random,
            String clientId, String secret, URI origin, String expectedScopes, CashbackTokenEncryption encryption,
            CashbackEntitlements entitlements) {
        if (!clientId.matches("[1-9][0-9]{0,18}") || secret.isBlank()) {
            throw new IllegalArgumentException("Credenciais de instalação Cashback inválidas.");
        }
        if (origin == null || !"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                || origin.getUserInfo() != null || origin.getQuery() != null || origin.getFragment() != null
                || !Set.of("", "/").contains(origin.getPath()) || origin.getPort() == 0 || origin.getPort() > 65535) {
            throw new IllegalArgumentException("Cashback exige uma origem HTTPS para instalação.");
        }
        this.db = db;
        this.client = client;
        this.clock = clock;
        this.random = random;
        this.clientId = clientId;
        this.secret = secret;
        this.origin = origin;
        this.expectedScopes = parseScopes(expectedScopes);
        this.encryption = encryption;
        this.entitlements = entitlements;
    }

    boolean matchesOrigin(boolean secure, String host, int port) {
        return secure && origin.getHost().equalsIgnoreCase(host)
                && (origin.getPort() == -1 ? 443 : origin.getPort()) == port;
    }

    String clientId() {
        return clientId;
    }

    String webhookUrl(String route) {
        int port = origin.getPort() == 443 ? -1 : origin.getPort();
        return UriComponentsBuilder.newInstance().scheme("https")
                .host(origin.getHost().toLowerCase(Locale.ROOT)).port(port)
                .path(ORDER_WEBHOOK_PATH).pathSegment(route).build().toUriString();
    }

    boolean verifiesWebhook(byte[] body, String signature) {
        return WebhookSecurityService.isValidBytes(body, signature, secret);
    }

    String orderCredential(long storeId, String protectedToken) {
        return encryption.decrypt(clientId, storeId, protectedToken);
    }

    Attempt begin() {
        String state = nonce();
        String browser = nonce();
        var now = clock.instant();
        db.update("DELETE FROM cashback_oauth_attempts WHERE expires_at <= ?", Timestamp.from(now));
        db.update("INSERT INTO cashback_oauth_attempts (attempt_key, expires_at) VALUES (?, ?)",
                attemptKey(state, browser), Timestamp.from(now.plus(ATTEMPT_LIFETIME)));
        URI authorization = UriComponentsBuilder.fromUriString(AUTHORIZE_URL)
                .queryParam("state", state)
                .buildAndExpand(clientId).toUri();
        return new Attempt(authorization, browser);
    }

    boolean claim(String state, String browser) {
        if (state == null || browser == null || !NONCE.matcher(state).matches()
                || !NONCE.matcher(browser).matches()) {
            return false;
        }
        return db.update("DELETE FROM cashback_oauth_attempts WHERE attempt_key = ? AND expires_at > ?",
                attemptKey(state, browser), Timestamp.from(clock.instant())) == 1;
    }

    @Transactional(timeout = 10)
    public Installation install(String code) {
        // O ID da loja só chega após a troca. Serialize as trocas do app para não
        // gravar por último um token que o provedor já substituiu em outro callback.
        db.queryForObject("SELECT id FROM cashback_oauth_lock WHERE id = 1 FOR UPDATE", Integer.class);
        var token = exchange(code);
        if (token == null || token.storeId() == null || token.storeId() <= 0
                || token.accessToken() == null || token.accessToken().isBlank()
                || token.accessToken().length() > 4096 || token.scope() == null) {
            throw new ExchangeFailed();
        }
        Set<String> granted;
        try {
            granted = parseScopes(token.scope());
        } catch (IllegalArgumentException ex) {
            throw new ExchangeFailed();
        }
        if (!granted.equals(expectedScopes)) {
            throw new ExchangeFailed();
        }
        long storeId = token.storeId();
        String protectedToken = encryption.encrypt(clientId, storeId, token.accessToken());
        String scopes = String.join(",", granted);
        var installedAt = Timestamp.from(clock.instant());
        String route = UUID.randomUUID().toString();
        db.update("""
                INSERT INTO cashback_installations (client_id, store_id, token_ciphertext, scopes, installed_at, webhook_route)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE token_ciphertext = ?, scopes = ?, installed_at = ?,
                    webhook_route = ?, orders_retry_after = NULL, revoked_at = NULL, generation = generation + 1
                """, clientId, storeId, protectedToken, scopes, installedAt, route, protectedToken, scopes, installedAt, route);
        db.update("""
                INSERT INTO cashback_webhook_provisions (client_id, store_id, generation, callback_url, next_attempt)
                SELECT client_id, store_id, generation, ?, installed_at
                FROM cashback_installations WHERE client_id = ? AND store_id = ?
                """, webhookUrl(route), clientId, storeId);
        Long generation = db.queryForObject("""
                SELECT generation FROM cashback_installations WHERE client_id = ? AND store_id = ?
                """, Long.class, clientId, storeId);
        if (generation == null || generation <= 0) {
            throw new IllegalStateException("Instalação Cashback sem geração vigente.");
        }
        var installation = new Installation(clientId, storeId, generation);
        // Primeira instalação abre o trial da loja; reinstalar preserva o
        // entitlement existente (inclusive vencido/revogado, sem reiniciar).
        entitlements.ensureOnInstall(installation);
        return installation;
    }

    private NuvemshopTokenResponse exchange(String code) {
        try {
            return client.post().uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new TokenRequest(clientId, secret, "authorization_code", code))
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw new ExchangeFailed();
                    })
                    .body(NuvemshopTokenResponse.class);
        } catch (RestClientException ex) {
            throw new ExchangeFailed();
        }
    }

    private String nonce() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private byte[] attemptKey(String state, String browser) {
        try {
            String input = clientId + ":" + state + ":" + browser;
            return MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponível.", ex);
        }
    }

    private static Set<String> parseScopes(String value) {
        var scopes = new TreeSet<String>();
        if (value.length() > 1024) {
            throw new IllegalArgumentException("Escopos Cashback inválidos.");
        }
        if (!value.isBlank()) {
            for (String part : value.split(",", -1)) {
                String scope = part.strip();
                if (!scope.matches("[a-z][a-z0-9_]{0,63}")) {
                    throw new IllegalArgumentException("Escopos Cashback inválidos.");
                }
                scopes.add(scope);
            }
        }
        return scopes;
    }

    record Attempt(URI authorization, String browserNonce) {}
    public record Installation(String clientId, long storeId, long generation) implements Serializable {}
    private record TokenRequest(
            @JsonProperty("client_id") String clientId,
            @JsonProperty("client_secret") String clientSecret,
            @JsonProperty("grant_type") String grantType,
            String code) {}
    static final class ExchangeFailed extends RuntimeException {}
}
