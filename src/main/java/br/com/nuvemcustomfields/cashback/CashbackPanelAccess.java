package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.config.MerchantUiModelInterceptor;
import br.com.nuvemcustomfields.restock.RestockAccess;
import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CashbackPanelAccess {
    public static final String PATH = "/admin/apps/cashback";
    static final String OWN_PATH = "/cashback/panel";
    static final String SESSION_KEY = "cashbackPanelInstallation";
    private final JdbcTemplate db;
    private final ObjectProvider<CashbackOAuth> oauth;
    private final CashbackPanelProperties properties;
    private final Clock clock;

    @Autowired
    CashbackPanelAccess(JdbcTemplate db, ObjectProvider<CashbackOAuth> oauth, CashbackPanelProperties properties) {
        this(db, oauth, properties, Clock.systemUTC());
    }

    CashbackPanelAccess(JdbcTemplate db, ObjectProvider<CashbackOAuth> oauth, CashbackPanelProperties properties,
                        Clock clock) {
        this.db = db;
        this.oauth = oauth;
        this.properties = properties;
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

    CashbackOAuth.Installation installation(long storeId) {
        var subscription = properties.testSubscriptions().get(storeId);
        return new CashbackOAuth.Installation(subscription.clientId(), storeId, subscription.generation());
    }

    boolean canAdjust(CashbackOAuth.Installation scope) {
        var subscription = properties.testSubscriptions().get(scope.storeId());
        return subscription != null && subscription.walletAdjustments()
                && scope.equals(installation(scope.storeId()));
    }

    private Decision checkInstallation(long storeId, CashbackOAuth.Installation sessionInstallation) {
        var subscription = properties.testSubscriptions().get(storeId);
        if (subscription == null || subscription.generation() <= 0 || subscription.validUntil() == null
                || !subscription.validUntil().isAfter(clock.instant())) {
            return Decision.DENIED;
        }
        CashbackOAuth app = oauth.getIfAvailable();
        if (app == null || !app.clientId().equals(subscription.clientId())) {
            return Decision.DENIED;
        }
        if (sessionInstallation != null && (!app.clientId().equals(sessionInstallation.clientId())
                || subscription.generation() != sessionInstallation.generation())) {
            return Decision.DENIED;
        }

        try {
            boolean installed = db.query("""
                    SELECT scopes FROM cashback_installations
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                    """, (row, index) -> CashbackOrderQueue.canReadOrders(row.getString("scopes")),
                    app.clientId(), storeId, subscription.generation()).stream().findFirst().orElse(false);
            return installed ? Decision.ALLOWED : Decision.DENIED;
        } catch (DataAccessException ex) {
            return Decision.UNAVAILABLE;
        }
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

    public enum Decision { ALLOWED, DENIED, UNAVAILABLE }
}
