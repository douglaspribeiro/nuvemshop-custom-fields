package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.restock.RestockAccess;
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

    @Autowired
    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway,
                                    StoreRepository stores, RestockAccess restock) {
        this.features = features;
        this.scheduledPixGateway = scheduledPixGateway;
        this.stores = stores;
        this.restock = restock;
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway) {
        this(features, scheduledPixGateway, null, null);
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, RestockAccess restock) {
        this(features, null, null, restock);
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

    @ModelAttribute("livePreviewVisible")
    public boolean livePreviewVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null && session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id
                && features.allows(id, FeatureAccessProperties.Feature.LIVE_PREVIEW);
    }

    @ModelAttribute("scheduledPixVisible")
    public boolean scheduledPixVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id)
                || scheduledPixGateway == null || !scheduledPixGateway.configured()) return false;
        return id > 0 && stores != null
                && (features.scheduledPixGlobalBr() || features.allows(id, FeatureAccessProperties.Feature.SCHEDULED_PIX))
                && stores.findByStoreId(id).map(features::allowsScheduledPix).orElse(false);
    }
}
