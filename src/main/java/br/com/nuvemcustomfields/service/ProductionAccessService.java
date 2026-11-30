package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProductionAccessService {
    public enum Role { MANAGER, OPERATOR }

    public record Member(String id, long storeId, String name, Role role) {
        public String actor() {
            return id;
        }
    }
    public record Access(Member member, Store store) {}
    public record Activation(Member member, String credential) {}
    public record RosterEntry(String id, String name, Role role, boolean active, boolean pending) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String MEMBER_COLUMNS = "id,store_id,name,role ";
    private final JdbcTemplate jdbc;
    private final StoreRepository stores;
    private final TransactionTemplate tx;

    public ProductionAccessService(JdbcTemplate jdbc, StoreRepository stores, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.stores = stores;
        this.tx = tx;
    }

    /**
     * Only the authenticated support route may invoke this operation after verifying the
     * responsible merchant through an established installation channel.
     */
    public String inviteFirstManager(long storeId, long ticketId, String name, String verification, String operator) {
        if (verification == null || verification.isBlank() || verification.length() > 160) throw invalid();
        return tx.execute(status -> {
            Store store = lockedStore(storeId);
            String installation = installation(store);
            Long managers = jdbc.queryForObject("""
                    select count(*) from production_members where store_id=? and installation=? and role='MANAGER'
                    and revoked_at is null and (credential_hash is not null or invite_expires_at>?)
                    """, Long.class, storeId, installation, Timestamp.from(Instant.now()));
            if (managers != null && managers > 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
            return invite(store, name, Role.MANAGER, operator, ticketId, verification.strip());
        });
    }

    public String inviteOperator(String managerId, String name) {
        return tx.execute(status -> {
            Access manager = requireManager(managerId);
            Store store = lockedStore(manager.store().getStoreId());
            requireManager(managerId);
            return invite(store, name, Role.OPERATOR, manager.member().id(), null, null);
        });
    }

    private String invite(Store store, String name, Role role, String issuer, Long ticketId, String verification) {
        if (name == null || name.isBlank() || name.strip().length() > 80) throw invalid();
        String secret = secret();
        Instant now = Instant.now();
        jdbc.update("""
                insert into production_members
                (id,store_id,installation,name,role,issuer,support_ticket_id,verification,created_at,invite_hash,invite_expires_at)
                values (?,?,?,?,?,?,?,?,?,?,?)
                """, UUID.randomUUID().toString(), store.getStoreId(), installation(store), name.strip(),
                role.name(), issuer, ticketId, verification, Timestamp.from(now), hash(secret),
                Timestamp.from(now.plus(30, ChronoUnit.MINUTES)));
        return secret;
    }

    public Activation activate(String code) {
        String digest = credentialHash(code);
        return tx.execute(status -> {
            var members = jdbc.query("select " + MEMBER_COLUMNS + """
                    from production_members where invite_hash=? and invite_expires_at>? and revoked_at is null
                    """, (rs, row) -> member(rs), digest, Timestamp.from(Instant.now()));
            Member member = members.stream().findFirst().orElseThrow(ProductionAccessService::denied);
            Store store = lockedStore(member.storeId());
            String credential = secret();
            int consumed = jdbc.update("""
                    update production_members set invite_hash=null,credential_hash=?
                    where id=? and store_id=? and installation=? and invite_hash=? and invite_expires_at>? and revoked_at is null
                    """, hash(credential), member.id(), store.getStoreId(), installation(store),
                    digest, Timestamp.from(Instant.now()));
            if (consumed != 1) throw denied();
            return new Activation(member, credential);
        });
    }

    public Access login(String credential) {
        String digest = credentialHash(credential);
        var ids = jdbc.queryForList("select id from production_members where credential_hash=? and revoked_at is null",
                String.class, digest);
        return require(ids.stream().findFirst().orElseThrow(ProductionAccessService::denied));
    }

    public Access require(String id) {
        if (id == null) throw denied();
        var members = jdbc.query("select " + MEMBER_COLUMNS + """
                from production_members where id=? and revoked_at is null and credential_hash is not null
                """, (rs, row) -> member(rs), id);
        Member member = members.stream().findFirst().orElseThrow(ProductionAccessService::denied);
        Store store = stores.findActiveByStoreId(member.storeId()).orElseThrow(ProductionAccessService::denied);
        if (!OrderProductionService.allowed(store)) throw denied();
        Long count = jdbc.queryForObject("""
                select count(*) from production_members where id=? and store_id=? and installation=?
                and revoked_at is null and credential_hash is not null
                """, Long.class, id, store.getStoreId(), installation(store));
        if (count == null || count != 1) throw denied();
        return new Access(member, store);
    }

    public List<RosterEntry> roster(String managerId) {
        Access manager = requireManager(managerId);
        return jdbc.query("""
                select id,name,role,(credential_hash is not null),
                (invite_hash is not null and invite_expires_at>current_timestamp(6))
                from production_members where store_id=? and installation=? and revoked_at is null
                order by created_at,id
                """, (rs, row) -> new RosterEntry(rs.getString(1), rs.getString(2), Role.valueOf(rs.getString(3)),
                rs.getBoolean(4), rs.getBoolean(5)), manager.store().getStoreId(), installation(manager.store()));
    }

    public void revokeOperator(String managerId, String operatorId) {
        tx.executeWithoutResult(status -> {
            Access manager = requireManager(managerId);
            Store store = lockedStore(manager.store().getStoreId());
            requireManager(managerId);
            int revoked = jdbc.update("""
                    update production_members set revoked_at=?,revoked_by=?,invite_hash=null,credential_hash=null
                    where id=? and store_id=? and installation=? and role='OPERATOR' and revoked_at is null
                    """, Timestamp.from(Instant.now()), managerId, operatorId, store.getStoreId(), installation(store));
            if (revoked != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        });
    }

    private Access requireManager(String id) {
        Access access = require(id);
        if (access.member().role() != Role.MANAGER) throw denied();
        return access;
    }

    private Store lockedStore(long storeId) {
        Store store = stores.findActiveByStoreIdForUpdate(storeId).orElseThrow(ProductionAccessService::denied);
        if (!OrderProductionService.allowed(store)) throw denied();
        return store;
    }

    private static Member member(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Member(rs.getString("id"), rs.getLong("store_id"), rs.getString("name"), Role.valueOf(rs.getString("role")));
    }

    private static String installation(Store store) {
        if (store.getAccessToken() == null || store.getAccessToken().isBlank()) throw denied();
        return hash("installation:" + store.getAccessToken());
    }

    private static String credentialHash(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{43}")) throw denied();
        return hash(value);
    }

    private static String secret() {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "production.access.denied");
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.access.invalid");
    }
}
