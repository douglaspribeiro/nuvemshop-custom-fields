package br.com.nuvemcustomfields;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import org.springframework.mock.web.MockHttpSession;

import java.time.Instant;

public final class BackofficeTestSession {
    private BackofficeTestSession() {}

    public static void backofficeAdmin(MockHttpSession session) {
        BackofficeSessionInterceptor.establish(session, new Operator(-1, "test-operator", Role.ADMIN, true, 1), Instant.now());
    }
}
