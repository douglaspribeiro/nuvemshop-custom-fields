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
import java.util.UUID;

class CashbackOperatorSession {
    private static final String AUTH = "cashbackOperatorAuthentication";
    private static final String ATTEMPTS = "cashbackOperatorAttempts";
    private static final Duration LIFETIME = Duration.ofMinutes(15);
    private static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(1);
    private final CashbackPanelProperties properties;
    private final Clock clock;

    CashbackOperatorSession(CashbackPanelProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    boolean configured(Installation scope) {
        var subscription = subscription(scope);
        return subscription != null && subscription.operators().values().stream()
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
        var subscription = subscription(scope);
        return subscription == null || id == null || !id.matches("[a-z0-9][a-z0-9_-]{0,47}")
                ? null : subscription.operators().get(id);
    }

    private CashbackPanelProperties.TestSubscription subscription(Installation scope) {
        var subscription = properties.testSubscriptions().get(scope.storeId());
        return subscription != null && subscription.walletAdjustments()
                && scope.clientId().equals(subscription.clientId()) && scope.generation() == subscription.generation()
                && subscription.validUntil() != null && clock.instant().isBefore(subscription.validUntil())
                ? subscription : null;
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
