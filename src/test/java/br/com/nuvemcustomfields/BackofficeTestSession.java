package br.com.nuvemcustomfields;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import org.springframework.mock.web.MockHttpSession;

import java.time.Instant;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public final class BackofficeTestSession {
    private static final Operator ADMIN = new Operator(-1, "test-operator", Role.ADMIN, true, 1);

    private BackofficeTestSession() {}

    public static void backofficeAdmin(MockHttpSession session) {
        BackofficeSessionInterceptor.establish(session, ADMIN, Instant.now());
    }

    public static OperatorAccounts testOperatorAccounts() {
        var accounts = mock(OperatorAccounts.class);
        when(accounts.current(ADMIN.id())).thenReturn(ADMIN);
        return accounts;
    }
}
