package br.com.nuvemcustomfields.backoffice;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OperatorAccountsTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OperatorAccounts accounts = new OperatorAccounts(jdbc);

    @Test
    void sourceCooldownPreventsLookupAndLogsNoClaimedIdentity() throws Exception {
        limit(12, Instant.now().plusSeconds(80).getEpochSecond(), Instant.now().plusSeconds(900).getEpochSecond());

        assertThat(accounts.authenticate("operador.nominal", "synthetic", "192.0.2.22")).isNull();

        verify(jdbc, never()).query(startsWith("select id, username"), any(RowMapper.class), anyString());
        verify(jdbc).update("insert into backoffice_operator_audit (operator_id, action, target, outcome) values (?, ?, ?, ?)",
                null, "LOGIN", null, "LIMITED");
    }

    @Test
    void expiredSourceAndAccountWindowsAllowLookupAndKeepFailureGeneric() throws Exception {
        limit(12, 0, 1);
        when(jdbc.query(startsWith("select id, username"), any(RowMapper.class), anyString())).thenReturn(List.of());

        assertThat(accounts.authenticate("Operador.Nominal", "synthetic", "192.0.2.22")).isNull();

        verify(jdbc).query(startsWith("select id, username"), any(RowMapper.class),
                org.mockito.ArgumentMatchers.eq("operador.nominal"));
        verify(jdbc).update("insert into backoffice_operator_audit (operator_id, action, target, outcome) values (?, ?, ?, ?)",
                null, "LOGIN", null, "DENIED");
    }

    @Test
    void revocationIncrementsVersionAndAuditsAdminAndTarget() {
        when(jdbc.update("update backoffice_operators set access_version = access_version + 1 where id = ?", 7L))
                .thenReturn(1);

        accounts.revoke(1, 7);

        verify(jdbc).update("insert into backoffice_operator_audit (operator_id, action, target, outcome) values (?, ?, ?, ?)",
                1L, "OPERATOR_REVOKE", "operator:7", "SUCCESS");
    }

    @Test
    void lastActiveAdminCannotBeDemotedOrDisabled() {
        when(jdbc.queryForList(startsWith("select id from backoffice_operators"), org.mockito.ArgumentMatchers.eq(Long.class)))
                .thenReturn(List.of(1L));

        assertThatThrownBy(() -> accounts.update(1, 1, OperatorAccounts.Role.SUPPORT, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> accounts.update(1, 1, OperatorAccounts.Role.ADMIN, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void limit(int failures, long nextAttempt, long expires) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getInt(1)).thenReturn(failures);
        when(row.getLong(2)).thenReturn(nextAttempt);
        when(row.getLong(3)).thenReturn(expires);
        when(jdbc.queryForObject(startsWith("select failures"), any(RowMapper.class), anyString()))
                .thenAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(row, 0));
    }
}
