package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.config.MerchantUiModelInterceptor;
import br.com.nuvemcustomfields.restock.RestockAccess;
import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Acesso ao painel Cashback: sessão da loja (ou sessão própria do app),
 * instalação vigente com leitura de pedidos e entitlement persistido ativo.
 * Instalação vigente sem entitlement (nunca concedido, trial/cortesia
 * vencidos ou revogado) é {@link Decision#PAYWALL}, distinto de
 * {@link Decision#DENIED} (sem sessão/instalação), para a tela mostrar a
 * oferta em vez de um 403 mudo. Reinstalar troca a geração, mas o
 * entitlement é da loja e continua valendo.
 */
@Component
public class CashbackPanelAccess {
    public static final String PATH = "/admin/apps/cashback";
    static final String OWN_PATH = "/cashback/panel";
    static final String SESSION_KEY = "cashbackPanelInstallation";
    private final JdbcTemplate db;
    private final ObjectProvider<CashbackOAuth> oauth;
    private final CashbackPanelProperties properties;
    private final CashbackEntitlements entitlements;
    private final Clock clock;

    @Autowired
    CashbackPanelAccess(JdbcTemplate db, ObjectProvider<CashbackOAuth> oauth,
                        CashbackPanelProperties properties, CashbackEntitlements entitlements) {
        this(db, oauth, properties, entitlements, Clock.systemUTC());
    }

    CashbackPanelAccess(JdbcTemplate db, ObjectProvider<CashbackOAuth> oauth,
                        CashbackPanelProperties properties, CashbackEntitlements entitlements, Clock clock) {
        this.db = db;
        this.oauth = oauth;
        this.properties = properties;
        this.entitlements = entitlements;
        this.clock = clock;
    }

    public Decision check(HttpSession session) {
        Long storeId = MerchantUiModelInterceptor.storeId(session);
        if (!properties.enabled() || storeId == null || storeId <= 0
                || MerchantUiModelInterceptor.isOperator(session) || ComplementInstallations.standalone(session)
                || session.getAttribute(RestockAccess.SESSION) != null) {
            return Decision.DENIED;
        }
        return checkInstallation(storeId, null);
    }

    Decision checkOwnSession(HttpSession session) {
        if (!properties.enabled() || session == null
                || !(session.getAttribute(SESSION_KEY) instanceof CashbackOAuth.Installation installation)) {
            return Decision.DENIED;
        }
        return checkInstallation(installation.storeId(), installation);
    }

    /** Instalação vigente da loja, ou {@code null} se não houver (corrida com desinstalação). */
    CashbackOAuth.Installation installation(long storeId) {
        CashbackOAuth app = oauth.getIfAvailable();
        if (app == null) {
            return null;
        }
        try {
            return currentInstallation(app.clientId(), storeId).orElse(null);
        } catch (DataAccessException ex) {
            return null;
        }
    }

    boolean canAdjust(CashbackOAuth.Installation scope) {
        try {
            return scope.equals(installation(scope.storeId()))
                    && entitlements.activeAt(scope.clientId(), scope.storeId(), clock.instant())
                            .map(CashbackEntitlements.Entitlement::walletAdjustments).orElse(false);
        } catch (DataAccessException ex) {
            return false;
        }
    }

    private Decision checkInstallation(long storeId, CashbackOAuth.Installation sessionInstallation) {
        CashbackOAuth app = oauth.getIfAvailable();
        if (app == null) {
            return Decision.DENIED;
        }
        if (sessionInstallation != null && !app.clientId().equals(sessionInstallation.clientId())) {
            return Decision.DENIED;
        }
        try {
            var current = currentInstallation(app.clientId(), storeId);
            if (current.isEmpty()) {
                return Decision.DENIED;
            }
            // Sessão própria de uma geração anterior não acompanha a
            // reinstalação: o lojista reautoriza e o entitlement da loja,
            // que não é por geração, volta a liberar o painel.
            if (sessionInstallation != null
                    && sessionInstallation.generation() != current.get().generation()) {
                return Decision.DENIED;
            }
            return entitlements.allows(app.clientId(), storeId, clock.instant())
                    ? Decision.ALLOWED : Decision.PAYWALL;
        } catch (DataAccessException ex) {
            return Decision.UNAVAILABLE;
        }
    }

    private Optional<CashbackOAuth.Installation> currentInstallation(String clientId, long storeId) {
        return db.query("""
                SELECT generation, scopes FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND revoked_at IS NULL
                """, (row, index) -> CashbackOrderQueue.canReadOrders(row.getString("scopes"))
                        ? new CashbackOAuth.Installation(clientId, storeId, row.getLong("generation"))
                        : null,
                clientId, storeId).stream().filter(Objects::nonNull).findFirst();
    }

    // Supplied only by a trusted authentication layer that verifies the individual and installation.
    public record MerchantOperator(CashbackOAuth.Installation installation, String name) implements Principal {
        public MerchantOperator {
            if (installation == null || name == null || !name.matches("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,63}")) {
                throw new IllegalArgumentException("Identidade de operador Cashback inválida");
            }
        }

        @Override
        public String getName() {
            return name;
        }
    }

    public enum Decision { ALLOWED, PAYWALL, DENIED, UNAVAILABLE }
}
