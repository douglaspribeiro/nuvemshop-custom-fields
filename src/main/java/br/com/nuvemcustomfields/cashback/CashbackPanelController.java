package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.config.MerchantUiModelInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.panel.enabled"}, havingValue = "true")
class CashbackPanelController {
    private final CashbackPanelAccess access;
    private final StoreRepository stores;

    CashbackPanelController(CashbackPanelAccess access, StoreRepository stores) {
        this.access = access;
        this.stores = stores;
    }

    @GetMapping(CashbackPanelAccess.PATH)
    String panel(HttpServletRequest request, HttpServletResponse response, Model model) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var session = request.getSession(false);
        var decision = access.check(session);
        Store store = decision == CashbackPanelAccess.Decision.ALLOWED
                ? stores.findActiveByStoreId(MerchantUiModelInterceptor.storeId(session)).orElse(null) : null;
        if (store == null) {
            boolean temporary = decision == CashbackPanelAccess.Decision.UNAVAILABLE;
            response.setStatus(temporary ? HttpServletResponse.SC_SERVICE_UNAVAILABLE : HttpServletResponse.SC_FORBIDDEN);
            model.addAttribute("cashbackPanelTemporary", temporary);
            return "cashback/unavailable";
        }

        model.addAttribute("store", store);
        model.addAttribute("newMerchantUi", true);
        model.addAttribute("cashbackPanelVisible", true);
        return "cashback/panel";
    }
}
