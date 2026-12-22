package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.config.MerchantUiModelInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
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
    private final CashbackOAuth oauth;

    CashbackPanelController(CashbackPanelAccess access, StoreRepository stores, CashbackOAuth oauth) {
        this.access = access;
        this.stores = stores;
        this.oauth = oauth;
    }

    @GetMapping(CashbackPanelAccess.PATH)
    String panel(HttpServletRequest request, HttpServletResponse response, Model model) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var session = request.getSession(false);
        var decision = access.check(session);
        Store store = decision == CashbackPanelAccess.Decision.ALLOWED
                ? stores.findActiveByStoreId(MerchantUiModelInterceptor.storeId(session)).orElse(null) : null;
        if (store == null) {
            return unavailable(response, model, decision);
        }
        model.addAttribute("store", store);
        return panelView(model);
    }

    @GetMapping(CashbackPanelAccess.OWN_PATH)
    String ownPanel(HttpServletRequest request, HttpServletResponse response, Model model) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        request.setAttribute(AppLocaleResolver.REQUEST_KEY, StoreLocale.forLanguageHeader(request.getLocale()));
        model.addAttribute("cashbackStandalone", true);
        var decision = oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())
                ? access.checkOwnSession(request.getSession(false)) : CashbackPanelAccess.Decision.DENIED;
        return decision == CashbackPanelAccess.Decision.ALLOWED ? panelView(model) : unavailable(response, model, decision);
    }

    private String panelView(Model model) {
        model.addAttribute("newMerchantUi", true);
        model.addAttribute("cashbackPanelVisible", true);
        return "cashback/panel";
    }

    private String unavailable(HttpServletResponse response, Model model, CashbackPanelAccess.Decision decision) {
        boolean temporary = decision == CashbackPanelAccess.Decision.UNAVAILABLE;
        response.setStatus(temporary ? HttpServletResponse.SC_SERVICE_UNAVAILABLE : HttpServletResponse.SC_FORBIDDEN);
        model.addAttribute("cashbackPanelTemporary", temporary);
        return "cashback/unavailable";
    }
}
