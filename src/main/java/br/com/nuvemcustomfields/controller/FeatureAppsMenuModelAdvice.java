package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class FeatureAppsMenuModelAdvice {
    private final FeatureAccessProperties features;
    private final EfiScheduledPixGateway scheduledPixGateway;
    private final StoreRepository stores;

    @Autowired
    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway,
                                    StoreRepository stores) {
        this.features = features;
        this.scheduledPixGateway = scheduledPixGateway;
        this.stores = stores;
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features, EfiScheduledPixGateway scheduledPixGateway) {
        this(features, scheduledPixGateway, null);
    }

    public FeatureAppsMenuModelAdvice(FeatureAccessProperties features) {
        this(features, null);
    }

    @ModelAttribute("appsMenuVisible")
    public boolean appsMenuVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long storeId)) return false;
        return features.allows(storeId, FeatureAccessProperties.Feature.APPS_MENU);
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
