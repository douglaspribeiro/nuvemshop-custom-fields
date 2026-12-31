package br.com.nuvemcustomfields.backoffice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class BackofficeBootstrapTest {

    @Test
    void createsFirstAdminWhenNoOperatorExists() {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("select count(*) from backoffice_operators", Long.class)).thenReturn(0L);
        when(jdbc.update(anyString(), eq("joao"), anyString())).thenReturn(1);
        when(jdbc.queryForObject("select id from backoffice_operators where username = ?", Long.class, "joao"))
                .thenReturn(7L);

        var accounts = new OperatorAccounts(jdbc);
        assertThat(accounts.bootstrapAdmin(" Joao ", "uma-senha-bem-forte-123")).isTrue();
        verify(jdbc).update(anyString(), eq("joao"), anyString());
    }

    @Test
    void neverTouchesExistingOperators() {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("select count(*) from backoffice_operators", Long.class)).thenReturn(2L);

        var accounts = new OperatorAccounts(jdbc);
        assertThat(accounts.bootstrapAdmin("joao", "uma-senha-bem-forte-123")).isFalse();
        verify(jdbc, never()).update(anyString(), eq("joao"), anyString());
    }

    @Test
    void runnerRequiresBothVariablesTogether() {
        var accounts = mock(OperatorAccounts.class);
        var bootstrap = new BackofficeBootstrap(accounts, "joao", "");
        assertThatThrownBy(() -> bootstrap.run(null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void runnerSeedsWhenBothVariablesPresent() {
        var accounts = mock(OperatorAccounts.class);
        new BackofficeBootstrap(accounts, "joao", "uma-senha-bem-forte-123").run(null);
        verify(accounts).bootstrapAdmin("joao", "uma-senha-bem-forte-123");
    }
}
