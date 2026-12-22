package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.cashback.CashbackPanelAccess;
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
    private final CashbackPanelAccess cashback;

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, RestockAccess restock, CashbackPanelAccess cashback) {
        this.restock = restock;
        this.features = features;
        this.cashback = cashback;
    }

    @ModelAttribute("cashbackPanelVisible")
    public boolean cashbackPanelVisible(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return (path.equals("/admin") || path.startsWith("/admin/")) && !path.equals(CashbackPanelAccess.PATH)
                && cashback.check(request.getSession(false)) == CashbackPanelAccess.Decision.ALLOWED;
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

    @ModelAttribute("scheduledPixVisible")
    public boolean scheduledPixVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null && session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id
                && features.allows(id, FeatureAccessProperties.Feature.SCHEDULED_PIX);
    }
}
