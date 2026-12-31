package br.com.nuvemcustomfields.backoffice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Seeds the first backoffice ADMIN from BACKOFFICE_BOOTSTRAP_USERNAME /
 * BACKOFFICE_BOOTSTRAP_PASSWORD so a fresh environment (e.g. staging) is
 * reachable. Runs only while no operator exists; existing accounts are
 * never changed. Remove the password variable after first boot.
 */
@Component
public class BackofficeBootstrap implements ApplicationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(BackofficeBootstrap.class);

    private final OperatorAccounts accounts;
    private final String username;
    private final String password;

    public BackofficeBootstrap(OperatorAccounts accounts,
            @Value("${backoffice.bootstrap.username:}") String username,
            @Value("${backoffice.bootstrap.password:}") String password) {
        this.accounts = accounts;
        this.username = username == null ? "" : username.strip();
        this.password = password == null ? "" : password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (username.isBlank() && password.isBlank()) {
            if (accounts.count() == 0) {
                LOGGER.warn("backoffice.bootstrap.missing no operator exists and "
                        + "BACKOFFICE_BOOTSTRAP_USERNAME/PASSWORD are not set; backoffice login is unavailable");
            }
            return;
        }
        if (username.isBlank() || password.isBlank()) {
            throw new IllegalStateException(
                    "Defina BACKOFFICE_BOOTSTRAP_USERNAME e BACKOFFICE_BOOTSTRAP_PASSWORD juntos, ou nenhum dos dois.");
        }
        accounts.bootstrapAdmin(username, password);
    }
}
