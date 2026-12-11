package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

class ProductionAccessServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final ProductionAccessService service = new ProductionAccessService(jdbc, stores, new TransactionTemplate(manager));
    private final Store store = new Store();
    private static final String CODE = "s".repeat(43);

    @BeforeEach
    void setup() {
        store.setStoreId(20L);
        store.setPlan(PlanType.PREMIUM_ULTRA);
        store.setAccessToken("test-installation");
        when(stores.findActiveByStoreId(20L)).thenReturn(Optional.of(store));
        when(stores.findActiveByStoreIdForUpdate(20L)).thenReturn(Optional.of(store));
        when(manager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
    }

    @Test
    void malformedAndUnknownCredentialsFailClosed() {
        assertDenied(() -> service.login("invalid"));
        assertDenied(() -> service.login(CODE));
        assertDenied(() -> service.activate(CODE));
    }

    @Test
    void concurrentActivationOnlyIssuesOneCredential() throws Exception {
        memberQuery("where invite_hash", "OPERATOR");
        when(jdbc.update(contains("set invite_hash=null,credential_hash"), any(String.class), eq("person-1"),
                eq(20L), any(String.class), any(String.class), any(Timestamp.class))).thenReturn(1, 0);

        var activated = service.activate(CODE);
        assertThat(activated.credential()).hasSize(43).isNotEqualTo(CODE);
        assertThat(activated.member().storeId()).isEqualTo(20L);
        assertDenied(() -> service.activate(CODE));
    }

    @Test
    void revokedOrReplacedInstallationCannotUseSession() throws Exception {
        memberQuery("where id=? and revoked_at is null", "OPERATOR");
        when(jdbc.queryForObject(contains("installation=?"), eq(Long.class), eq("person-1"), eq(20L), any(String.class)))
                .thenReturn(1L, 0L);

        assertThat(service.require("person-1").store().getStoreId()).isEqualTo(20L);
        assertDenied(() -> service.require("person-1"));
    }

    @Test
    void nonUltraStoreAndOperatorCannotManageTeam() throws Exception {
        memberQuery("where id=? and revoked_at is null", "OPERATOR");
        when(jdbc.queryForObject(contains("installation=?"), eq(Long.class), eq("person-1"), eq(20L), any(String.class))).thenReturn(1L);

        assertDenied(() -> service.inviteOperator("person-1", "Outra pessoa"));
        store.setPlan(PlanType.FREE);
        assertDenied(() -> service.require("person-1"));
    }

    @Test
    void revocationTargetsOnlyAnOperatorFromTheManagersInstallation() throws Exception {
        memberQuery("where id=? and revoked_at is null", "MANAGER");
        when(jdbc.queryForObject(contains("installation=?"), eq(Long.class), eq("person-1"), eq(20L), any(String.class))).thenReturn(1L);

        assertThatThrownBy(() -> service.revokeOperator("person-1", "other-store"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(jdbc).update(contains("store_id=? and installation=? and role='OPERATOR'"), any(Timestamp.class),
                eq("person-1"), eq("other-store"), eq(20L), any(String.class));
    }

    @SuppressWarnings("unchecked")
    private void memberQuery(String where, String role) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("id")).thenReturn("person-1");
        when(rs.getLong("store_id")).thenReturn(20L);
        when(rs.getString("name")).thenReturn("Pessoa");
        when(rs.getString("role")).thenReturn(role);
        when(jdbc.query(contains(where), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(inv -> List.of(((RowMapper<?>) inv.getArgument(1)).mapRow(rs, 0)));
    }

    private static void assertDenied(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
