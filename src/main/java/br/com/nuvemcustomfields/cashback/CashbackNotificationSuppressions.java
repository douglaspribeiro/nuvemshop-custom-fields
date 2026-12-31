package br.com.nuvemcustomfields.cashback;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Global (cross-store) suppression list for buyer cashback e-mail.
 *
 * <p>The queue already consults {@code cashback_notification_suppressions}
 * under lock before every attempt ({@link CashbackNotificationQueue#suppressed});
 * this class is the missing writer: SES permanent bounce / complaint /
 * subscription opt-out and the one-click unsubscribe link all land here.
 * The first recorded reason wins and replays are idempotent. Addresses are
 * stored lower-cased, exactly as the queue looks them up; they are never
 * logged.
 */
final class CashbackNotificationSuppressions {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackNotificationSuppressions.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate db;
    private final TransactionTemplate independent;

    CashbackNotificationSuppressions(JdbcTemplate db, PlatformTransactionManager manager) {
        this.db = db;
        // Token issue / unsubscribe must commit even if the surrounding
        // delivery transaction later rolls back after SES accepted the mail.
        this.independent = new TransactionTemplate(manager);
        this.independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    enum Reason { BOUNCE, COMPLAINT, UNSUBSCRIBE }

    /** @return true when this call recorded the suppression (false on replay). */
    boolean suppress(String email, Reason reason, Instant at) {
        String recipient = normalize(email);
        if (recipient == null) {
            return false;
        }
        try {
            db.update("INSERT INTO cashback_notification_suppressions (recipient, reason, recorded_at) VALUES (?, ?, ?)",
                    recipient, reason.name(), utc(at));
        } catch (DuplicateKeyException alreadySuppressed) {
            return false;
        }
        LOG.info("cashback.notification.suppressed reason={}", reason);
        return true;
    }

    boolean isSuppressed(String email) {
        String recipient = normalize(email);
        return recipient != null && !db.queryForList(
                "SELECT recipient FROM cashback_notification_suppressions WHERE recipient = ?",
                String.class, recipient).isEmpty();
    }

    Optional<Reason> reasonOf(String email) {
        String recipient = normalize(email);
        if (recipient == null) {
            return Optional.empty();
        }
        return db.queryForList("SELECT reason FROM cashback_notification_suppressions WHERE recipient = ?",
                String.class, recipient).stream().findFirst()
                .map(value -> {
                    try {
                        return Reason.valueOf(value);
                    } catch (IllegalArgumentException legacyRow) {
                        return null;
                    }
                });
    }

    /**
     * Issues a fresh 256-bit unsubscribe token for the recipient. Only its
     * SHA-256 hash is persisted, so a database leak does not yield usable
     * links and the address never travels inside the URL.
     */
    String issueUnsubscribeToken(String email, Instant at) {
        String recipient = normalize(email);
        if (recipient == null) {
            throw new IllegalArgumentException("Destinatário inválido para descadastro.");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        independent.executeWithoutResult(status -> db.update(
                "INSERT INTO cashback_notification_unsubscribe_tokens (token_hash, recipient, created_at) VALUES (?, ?, ?)",
                hash(token), recipient, utc(at)));
        return token;
    }

    /** @return true when the token was known and the address is now suppressed. */
    boolean unsubscribe(String token, Instant at) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            return false;
        }
        return Boolean.TRUE.equals(independent.execute(status -> db.queryForList(
                "SELECT recipient FROM cashback_notification_unsubscribe_tokens WHERE token_hash = ?",
                String.class, hash(token)).stream().findFirst()
                .map(recipient -> {
                    suppress(recipient, Reason.UNSUBSCRIBE, at);
                    return true;
                }).orElse(false)));
    }

    static String normalize(String email) {
        if (email == null) {
            return null;
        }
        String recipient = email.strip().toLowerCase(Locale.ROOT);
        return CashbackNotificationEmails.isMailbox(recipient) ? recipient : null;
    }

    static String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static LocalDateTime utc(Instant time) {
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }
}
