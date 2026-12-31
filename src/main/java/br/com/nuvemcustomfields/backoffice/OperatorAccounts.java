package br.com.nuvemcustomfields.backoffice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Service
public class OperatorAccounts {
    public enum Role { ADMIN, SUPPORT }

    public record Operator(long id, String username, Role role, boolean active, long version) {}
    public record Event(Long operatorId, Instant occurredAt, String action, String target, String outcome) {}
    private record Credential(Operator operator, String hash) {}
    private record Limit(int failures, long nextAttemptAt, long expiresAt) {}

    private static final Logger LOGGER = LoggerFactory.getLogger(OperatorAccounts.class);
    private static final long LIMIT_WINDOW_SECONDS = 900;
    private static final String ACCOUNT_COLUMNS = "id, username, role, active, access_version";
    private static final RowMapper<Operator> OPERATOR = (row, index) -> new Operator(
            row.getLong("id"), row.getString("username"), Role.valueOf(row.getString("role")),
            row.getBoolean("active"), row.getLong("access_version"));

    private final JdbcTemplate jdbc;

    public OperatorAccounts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Operator authenticate(String input, String password, String source) {
        String username = normalize(input);
        long now = Instant.now().getEpochSecond();
        String sourceKey = digest("source:" + source);
        Limit sourceLimit = lockLimit(sourceKey, now);
        if (sourceLimit.nextAttemptAt() > now) {
            audit(null, "LOGIN", null, "LIMITED");
            return null;
        }
        String accountKey = digest("account:" + (validUsername(username) ? username : ""));
        Limit accountLimit = lockLimit(accountKey, now);
        if (accountLimit.nextAttemptAt() > now) {
            fail(sourceKey, sourceLimit, 10, now);
            audit(null, "LOGIN", null, "LIMITED");
            return null;
        }
        Credential credential = validUsername(username) ? jdbc.query(
                "select " + ACCOUNT_COLUMNS + ", password_hash from backoffice_operators where username = ?",
                (row, index) -> new Credential(OPERATOR.mapRow(row, index), row.getString("password_hash")),
                username).stream().findFirst().orElse(null) : null;
        boolean matched = OperatorPasswords.matches(password, credential == null ? null : credential.hash());
        if (matched && credential.operator().active()) {
            jdbc.update("delete from backoffice_login_limits where bucket = ?", accountKey);
            audit(credential.operator().id(), "LOGIN", null, "SUCCESS");
            return credential.operator();
        }
        fail(accountKey, accountLimit, 5, now);
        fail(sourceKey, sourceLimit, 10, now);
        audit(null, "LOGIN", null, "DENIED");
        return null;
    }

    private Limit lockLimit(String key, long now) {
        jdbc.update("""
                insert into backoffice_login_limits (bucket, expires_at) values (?, ?)
                on duplicate key update bucket = bucket
                """, key, now + LIMIT_WINDOW_SECONDS);
        Limit limit = Objects.requireNonNull(jdbc.queryForObject(
                "select failures, next_attempt_at, expires_at from backoffice_login_limits where bucket = ? for update",
                (row, index) -> new Limit(row.getInt(1), row.getLong(2), row.getLong(3)), key));
        return limit.expiresAt() <= now ? new Limit(0, 0, now + LIMIT_WINDOW_SECONDS) : limit;
    }

    private void fail(String key, Limit limit, int threshold, long now) {
        int failures = Math.min(limit.failures() + 1, 30);
        long delay = failures < threshold ? 0 : Math.min(300, 1L << (failures - threshold));
        jdbc.update("""
                update backoffice_login_limits set failures = ?, next_attempt_at = ?, expires_at = ? where bucket = ?
                """, failures, now + delay, now + LIMIT_WINDOW_SECONDS, key);
        if (failures == threshold) LOGGER.warn("backoffice.login.rate_limit_threshold");
    }

    @Scheduled(initialDelay = 900_000, fixedDelay = 900_000)
    public void expireLimits() {
        jdbc.update("delete from backoffice_login_limits where expires_at <= ?", Instant.now().getEpochSecond());
    }

    public Operator current(long id) {
        return jdbc.query("select " + ACCOUNT_COLUMNS + " from backoffice_operators where id = ?",
                OPERATOR, id).stream().findFirst().orElse(null);
    }

    public long count() {
        Long total = jdbc.queryForObject("select count(*) from backoffice_operators", Long.class);
        return total == null ? 0 : total;
    }

    /**
     * Creates the first ADMIN from deployment configuration, only while no
     * operator exists. Never overwrites or resets an existing account, so the
     * bootstrap variables can stay set (or be removed) after first boot.
     */
    @Transactional
    public boolean bootstrapAdmin(String input, String password) {
        if (count() > 0) return false;
        String username = normalize(input);
        if (!validUsername(username)) throw new IllegalArgumentException("Informe um nome de operador válido.");
        String hash = OperatorPasswords.hash(username, password);
        try {
            jdbc.update("insert into backoffice_operators (username, password_hash, role) values (?, ?, 'ADMIN')",
                    username, hash);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            return false;
        }
        Long id = jdbc.queryForObject("select id from backoffice_operators where username = ?", Long.class, username);
        audit(id, "OPERATOR_BOOTSTRAP", "operator:" + id, "SUCCESS");
        LOGGER.info("backoffice.bootstrap.admin_created username={}", username);
        return true;
    }

    public List<Operator> list() {
        return jdbc.query("select " + ACCOUNT_COLUMNS + " from backoffice_operators order by username", OPERATOR);
    }

    @Transactional
    public void create(long actor, String input, Role role, String password) {
        String username = normalize(input);
        if (!validUsername(username)) throw new IllegalArgumentException("Informe um nome de operador válido.");
        String hash = OperatorPasswords.hash(username, password);
        jdbc.update("insert into backoffice_operators (username, password_hash, role) values (?, ?, ?)",
                username, hash, role.name());
        Long id = jdbc.queryForObject("select id from backoffice_operators where username = ?", Long.class, username);
        audit(actor, "OPERATOR_CREATE", "operator:" + id, "SUCCESS");
    }

    @Transactional
    public void update(long actor, long id, Role role, boolean active) {
        var admins = jdbc.queryForList("""
                select id from backoffice_operators where active = true and role = 'ADMIN' order by id for update
                """, Long.class);
        if (admins.size() == 1 && admins.contains(id) && (!active || role != Role.ADMIN)) {
            throw new IllegalArgumentException("Mantenha pelo menos um Admin ativo.");
        }
        requireUpdated(jdbc.update("""
                update backoffice_operators set role = ?, active = ?, access_version = access_version + 1 where id = ?
                """, role.name(), active, id));
        audit(actor, "OPERATOR_UPDATE", "operator:" + id, "SUCCESS");
    }

    @Transactional
    public void reset(long actor, long id, String password) {
        Operator operator = current(id);
        if (operator == null) throw new IllegalArgumentException("Operador não encontrado.");
        requireUpdated(jdbc.update("""
                update backoffice_operators set password_hash = ?, access_version = access_version + 1 where id = ?
                """, OperatorPasswords.hash(operator.username(), password), id));
        jdbc.update("delete from backoffice_login_limits where bucket = ?", digest("account:" + operator.username()));
        audit(actor, "OPERATOR_RESET", "operator:" + id, "SUCCESS");
    }

    @Transactional
    public void revoke(long actor, long id) {
        requireUpdated(jdbc.update("update backoffice_operators set access_version = access_version + 1 where id = ?", id));
        audit(actor, "OPERATOR_REVOKE", "operator:" + id, "SUCCESS");
    }

    public void audit(Long actor, String action, String target, String outcome) {
        jdbc.update("insert into backoffice_operator_audit (operator_id, action, target, outcome) values (?, ?, ?, ?)",
                actor, action, target, outcome);
    }

    public List<Event> events(String target) {
        return jdbc.query("""
                select operator_id, occurred_at, action, target, outcome from backoffice_operator_audit
                where (? is null or target = ?) order by id desc limit 100
                """, (row, index) -> {
            Timestamp time = row.getTimestamp("occurred_at");
            return new Event(row.getObject("operator_id", Long.class), time.toInstant(),
                    row.getString("action"), row.getString("target"), row.getString("outcome"));
        }, target, target);
    }

    private static void requireUpdated(int changed) {
        if (changed != 1) throw new IllegalArgumentException("Operador não encontrado.");
    }

    private static String normalize(String username) {
        return username.strip().toLowerCase(Locale.ROOT);
    }

    private static boolean validUsername(String username) {
        return username.matches("[a-z0-9][a-z0-9._@-]{2,99}");
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
