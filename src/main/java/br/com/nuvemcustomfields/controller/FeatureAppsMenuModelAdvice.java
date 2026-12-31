package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.cashback.CashbackPanelAccess;
import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.restock.RestockAccess;
import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class FeatureAppsMenuModelAdvice {
    private final FeatureAccessProperties features;
    private final EfiScheduledPixGateway scheduledPixGateway;
    private final StoreRepository stores;
    private final RestockAccess restock;
    private final GlobalReleaseFlags releaseFlags;
    private final CashbackPanelAccess cashback;

    @Autowired
    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway,
                                    StoreRepository stores, RestockAccess restock, GlobalReleaseFlags releaseFlags,
                                    CashbackPanelAccess cashback) {
        this.features = features;
        this.scheduledPixGateway = scheduledPixGateway;
        this.stores = stores;
        this.restock = restock;
        this.releaseFlags = releaseFlags;
        this.cashback = cashback;
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway,
                                    StoreRepository stores, RestockAccess restock, GlobalReleaseFlags releaseFlags) {
        this(features, scheduledPixGateway, stores, restock, releaseFlags, null);
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway) {
        this(features, scheduledPixGateway, null, null, null);
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, RestockAccess restock) {
        this(features, restock, null);
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, RestockAccess restock,
                                    CashbackPanelAccess cashback) {
        this(features, null, null, restock, null, cashback);
    }

    @ModelAttribute("cashbackPanelVisible")
    public boolean cashbackPanelVisible(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (cashback == null || !(path.equals("/admin") || path.startsWith("/admin/"))
                || path.equals(CashbackPanelAccess.PATH)) {
            return false;
        }
        var decision = cashback.check(request.getSession(false));
        // PAYWALL também aparece: loja instalada sem entitlement descobre a
        // oferta em vez de o Cashback simplesmente sumir do menu.
        return decision == CashbackPanelAccess.Decision.ALLOWED
                || decision == CashbackPanelAccess.Decision.PAYWALL;
    }

    @ModelAttribute("standaloneComplements")
    public boolean standaloneComplements(HttpServletRequest request) {
        return ComplementInstallations.standalone(request.getSession(false));
    }

    @ModelAttribute("appsMenuVisible")
    public boolean appsMenuVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long storeId)) return false;
        return features.allows(storeId, FeatureAccessProperties.Feature.APPS_MENU);
    }

    @ModelAttribute("productComplementsVisible")
    public boolean productComplementsVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long storeId)) return false;
        return features.allows(storeId, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS);
    }

    @ModelAttribute("restockVisible")
    public boolean restockVisible(HttpServletRequest request) {
        var session=request.getSession(false);
        if (session==null || !request.getRequestURI().startsWith(request.getContextPath()+"/admin")
                || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id)) return false;
        return features.allows(id,FeatureAccessProperties.Feature.RESTOCK) || (restock != null && restock.installed(id));
    }

    @ModelAttribute("scheduledPixVisible")
    public boolean scheduledPixVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id)
                || scheduledPixGateway == null || !scheduledPixGateway.configured()) return false;
        return id > 0 && stores != null && releaseFlags != null
                && stores.findActiveByStoreId(id).map(releaseFlags::allowsScheduledPix).orElse(false);
    }
}
