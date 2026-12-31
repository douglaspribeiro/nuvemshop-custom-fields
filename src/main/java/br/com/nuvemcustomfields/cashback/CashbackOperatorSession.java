package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPanelAccess.MerchantOperator;
import br.com.nuvemcustomfields.cashback.CashbackPanelProperties.OperatorCredential;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;

class CashbackOperatorSession {
    private static final String AUTH = "cashbackOperatorAuthentication";
    private static final String ATTEMPTS = "cashbackOperatorAttempts";
    private static final Duration LIFETIME = Duration.ofMinutes(15);
    private static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(1);
    private final CashbackPanelProperties properties;
    private final CashbackEntitlements entitlements;
    private final Clock clock;

    CashbackOperatorSession(CashbackPanelProperties properties, CashbackEntitlements entitlements, Clock clock) {
        this.properties = properties;
        this.entitlements = entitlements;
        this.clock = clock;
    }

    boolean configured(Installation scope) {
        return adjustmentsEnabled(scope) && credentials(scope).values().stream()
                .anyMatch(credential -> clock.instant().isBefore(credential.validUntil()));
    }

    boolean authenticate(HttpSession session, Installation scope, String id, String key) {
        synchronized (session) {
            Instant now = clock.instant();
            var attempts = session.getAttribute(ATTEMPTS) instanceof Attempts current && now.isBefore(current.until())
                    ? current : new Attempts(now.plus(ATTEMPT_WINDOW), 0);
            if (attempts.count() >= 5) {
                return false;
            }
            session.setAttribute(ATTEMPTS, new Attempts(attempts.until(), attempts.count() + 1));
            var credential = credential(scope, id);
            if (credential == null || !now.isBefore(credential.validUntil())
                    || key == null || !key.matches("[A-Za-z0-9_-]{43}")
                    || !MessageDigest.isEqual(digest(key), HexFormat.of().parseHex(credential.digest()))) {
                return false;
            }

            // The grant can only be resumed while this exact credential remains provisioned.
            session.setAttribute(AUTH, new Grant(scope, id, credential.digest(), now.plus(LIFETIME), UUID.randomUUID().toString()));
            session.removeAttribute(ATTEMPTS);
            return true;
        }
    }

    Authorization authorization(HttpSession session, Installation scope) {
        synchronized (session) {
            if (!(session.getAttribute(AUTH) instanceof Grant grant)) {
                return null;
            }
            var credential = scope.equals(grant.scope()) ? credential(scope, grant.id()) : null;
            Instant now = clock.instant();
            if (credential == null || !now.isBefore(credential.validUntil()) || !now.isBefore(grant.until())
                    || !credential.digest().equals(grant.digest())) {
                end(session);
                return null;
            }
            return new Authorization(new MerchantOperator(scope, "cashback:" + grant.id()), grant.formToken());
        }
    }

    void end(HttpSession session) {
        session.removeAttribute(AUTH);
    }

    private OperatorCredential credential(Installation scope, String id) {
        return !adjustmentsEnabled(scope) || id == null || !id.matches("[a-z0-9][a-z0-9_-]{0,47}")
                ? null : credentials(scope).get(id);
    }

    private Map<String, OperatorCredential> credentials(Installation scope) {
        var operators = properties.operators().get(scope.storeId());
        return operators == null ? Map.of() : operators.credentials();
    }

    // A credencial nominal continua provisionada por configuração, mas só vale
    // com entitlement ativo da loja e ajustes de carteira habilitados nele.
    // E a credencial só vale para a geração vigente da instalação.
    private boolean adjustmentsEnabled(Installation scope) {
        try {
            return entitlements.isCurrentInstallation(scope)
                    && entitlements.activeAt(scope.clientId(), scope.storeId(), clock.instant())
                    .map(CashbackEntitlements.Entitlement::walletAdjustments).orElse(false);
        } catch (DataAccessException ex) {
            return false;
        }
    }

    private static byte[] digest(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponível", ex);
        }
    }

    record Authorization(MerchantOperator operator, String formToken) {}

    private record Grant(Installation scope, String id, String digest, Instant until, String formToken)
            implements Serializable {}
    private record Attempts(Instant until, int count) implements Serializable {}
}
