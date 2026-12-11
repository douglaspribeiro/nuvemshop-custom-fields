package br.com.nuvemcustomfields.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * NC-61: Strict 1x-per-(store_id, email_type) database guard for automated and lifecycle emails.
 * Only explicitly classified transactional/human-initiated types (SUPPORT, FEATURE_REQUEST, MANUAL)
 * may be sent per event; every other email type (including ACTIVATION_*, WINBACK_*, CONFIGURATION_PAUSE,
 * RENEWAL_FAILURE, and any unclassified type as fail-closed default) is strictly capped at 1 dispatch per store.
 */
@Service
public class EmailDispatchGuardService {

    private static final Logger LOGGER = LoggerFactory.getLogger(EmailDispatchGuardService.class);

    public enum Policy {
        ONCE_PER_STORE,
        PER_EVENT
    }

    /** Explicit transactional / human-initiated email types that legitimately occur per event. */
    public static final Set<String> PER_EVENT_TYPES = Set.of(
            "SUPPORT",
            "FEATURE_REQUEST",
            "MANUAL"
    );

    /** Known automated lifecycle/campaign email types strictly limited to 1 dispatch per store. */
    public static final Set<String> KNOWN_ONCE_PER_STORE_TYPES = Set.of(
            "ACTIVATION_D3",
            "ACTIVATION_D7",
            "ACTIVATION_D11",
            "ACTIVATION_D15",
            "WINBACK_FEEDBACK",
            "WINBACK_FOLLOWUP",
            "WINBACK_FEATURE_DELIVERED",
            "CONFIGURATION_PAUSE",
            "RENEWAL_FAILURE"
    );

    public static final class DuplicateEmailDispatchException extends IllegalStateException {
        private final long storeId;
        private final String emailType;

        public DuplicateEmailDispatchException(long storeId, String emailType) {
            super("Envio duplicado bloqueado para loja " + storeId + " e tipo " + emailType + ".");
            this.storeId = storeId;
            this.emailType = emailType;
        }

        public long storeId() { return storeId; }
        public String emailType() { return emailType; }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public EmailDispatchGuardService(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public static String normalizeType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Tipo de e-mail não classificado.");
        }
        String normalized = raw.strip().toUpperCase(Locale.ROOT);
        if (normalized.length() > 64) {
            normalized = normalized.substring(0, 64);
        }
        return normalized;
    }

    public static String activationType(String step) {
        return normalizeType("ACTIVATION_" + step);
    }

    public static String winbackType(String step) {
        return normalizeType("WINBACK_" + step);
    }

    public static Policy policyFor(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            return Policy.ONCE_PER_STORE;
        }
        String normalized = normalizeType(rawType);
        return PER_EVENT_TYPES.contains(normalized) ? Policy.PER_EVENT : Policy.ONCE_PER_STORE;
    }

    public static boolean isOncePerStore(String rawType) {
        return policyFor(rawType) == Policy.ONCE_PER_STORE;
    }

    public boolean alreadyDispatched(long storeId, String rawType) {
        return alreadyDispatchedForOtherSource(storeId, rawType, null);
    }

    public boolean alreadyDispatchedForOtherSource(long storeId, String rawType, String allowedSourceKey) {
        String type = normalizeType(rawType);
        if (!isOncePerStore(type)) {
            return false;
        }
        var existing = jdbc.query(
                "select source_key, dispatched_at from email_dispatch_once_guard where store_id=? and email_type=?",
                (rs, rowNum) -> new Object[] { rs.getString(1), rs.getTimestamp(2) },
                storeId, type);
        if (existing.isEmpty()) {
            return false;
        }
        String recordedSource = (String) existing.getFirst()[0];
        Timestamp dispatchedAt = (Timestamp) existing.getFirst()[1];
        if (dispatchedAt != null) {
            return true;
        }
        return allowedSourceKey == null || allowedSourceKey.isBlank() || !allowedSourceKey.equals(recordedSource);
    }

    /**
     * Atomically reserves the single allowed dispatch for (store_id, email_type) in RESERVED state (dispatched_at IS NULL).
     * Returns true strictly when the INSERT succeeds; never returns true on duplicate PK (even if source_key matches),
     * preventing concurrent duplicate wins with deterministic source keys.
     */
    public boolean tryReserve(long storeId, String rawType, String sourceKey) {
        String type = normalizeType(rawType);
        if (!isOncePerStore(type)) {
            return true;
        }
        String trimmedSource = trimSource(sourceKey);
        try {
            Boolean inserted = tx.execute(status -> {
                jdbc.update(
                        "insert into email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at) values (?, ?, ?, ?, ?)",
                        storeId, type, trimmedSource, Timestamp.from(Instant.now()), null);
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(inserted);
        } catch (DataIntegrityViolationException duplicate) {
            LOGGER.info("email.once_guard.blocked store_id={} email_type={} source_key={}", storeId, type, trimmedSource);
            return false;
        }
    }

    /**
     * Transport-level fail-closed guard invoked right before SMTP delivery.
     * Atomically transitions directly to DISPATCHED (on fresh INSERT) or consumes a matching RESERVED row
     * exactly once via UPDATE ... WHERE dispatched_at IS NULL. Any replay (including identical source_key or
     * V99 historical backfill) throws DuplicateEmailDispatchException before SMTP.
     */
    public void enforceAtTransport(long storeId, String rawType, String sourceKey) {
        String type = normalizeType(rawType);
        if (!isOncePerStore(type)) {
            return;
        }
        String trimmedSource = trimSource(sourceKey);
        Timestamp now = Timestamp.from(Instant.now());
        try {
            Boolean inserted = tx.execute(status -> {
                jdbc.update(
                        "insert into email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at) values (?, ?, ?, ?, ?)",
                        storeId, type, trimmedSource, now, now);
                return Boolean.TRUE;
            });
            if (Boolean.TRUE.equals(inserted)) {
                return;
            }
        } catch (DataIntegrityViolationException duplicate) {
            if (trimmedSource != null) {
                Integer updated = tx.execute(status -> jdbc.update(
                        "update email_dispatch_once_guard set dispatched_at=? where store_id=? and email_type=? and source_key=? and dispatched_at is null",
                        now, storeId, type, trimmedSource));
                if (updated != null && updated == 1) {
                    return;
                }
            }
        }
        LOGGER.info("email.once_guard.transport_blocked store_id={} email_type={} source_key={}", storeId, type, trimmedSource);
        throw new DuplicateEmailDispatchException(storeId, type);
    }

    private static String trimSource(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            return null;
        }
        return sourceKey.length() > 120 ? sourceKey.substring(0, 120) : sourceKey;
    }
}
