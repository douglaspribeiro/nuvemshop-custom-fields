package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.restock.RestockAccess;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.complements.ComplementInstallations;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class FeatureAppsMenuModelAdvice {
    private final FeatureAccessProperties features;

    private final RestockAccess restock;

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, RestockAccess restock) {
        this.restock = restock;
        this.features = features;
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
        return features.allows(id,FeatureAccessProperties.Feature.RESTOCK) || restock.installed(id);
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
        return session != null && session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id
                && features.allows(id, FeatureAccessProperties.Feature.SCHEDULED_PIX);
    }
}
