package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.config.MerchantUiModelInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.panel.enabled"}, havingValue = "true")
class CashbackPanelController {
    private static final String POLICY_CSRF = "cashbackRefundPolicyCsrf";
    private final CashbackPanelAccess access;
    private final StoreRepository stores;
    private final CashbackOAuth oauth;

    private final CashbackRefundPolicy policies;

    CashbackPanelController(CashbackPanelAccess access, StoreRepository stores, CashbackOAuth oauth,
            CashbackRefundPolicy policies) {
        this.access = access;
        this.stores = stores;
        this.oauth = oauth;
        this.policies = policies;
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
        addPolicy(model, session, access.installation(store.getStoreId()), CashbackPanelAccess.PATH);
        return panelView(model);
    }

    @GetMapping(CashbackPanelAccess.OWN_PATH)
    String ownPanel(HttpServletRequest request, HttpServletResponse response, Model model) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        request.setAttribute(AppLocaleResolver.REQUEST_KEY, StoreLocale.forLanguageHeader(request.getLocale()));
        model.addAttribute("cashbackStandalone", true);
        var decision = oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())
                ? access.checkOwnSession(request.getSession(false)) : CashbackPanelAccess.Decision.DENIED;
        if (decision != CashbackPanelAccess.Decision.ALLOWED) {
            return unavailable(response, model, decision);
        }
        var session = request.getSession(false);
        addPolicy(model, session, (CashbackOAuth.Installation) session.getAttribute(CashbackPanelAccess.SESSION_KEY),
                CashbackPanelAccess.OWN_PATH);
        return panelView(model);
    }

    @PostMapping(CashbackPanelAccess.PATH + "/refund-policy")
    ResponseEntity<Void> savePolicy(HttpServletRequest request, @RequestParam String csrf,
            @RequestParam CashbackRefundPolicy.Mode mode) {
        var session = request.getSession(false);
        if (!validCsrf(session, csrf) || access.check(session) != CashbackPanelAccess.Decision.ALLOWED) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        long storeId = MerchantUiModelInterceptor.storeId(session);
        if (stores.findActiveByStoreId(storeId).isEmpty()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return save(access.installation(storeId), mode, CashbackPanelAccess.PATH);
    }

    @PostMapping(CashbackPanelAccess.OWN_PATH + "/refund-policy")
    ResponseEntity<Void> saveOwnPolicy(HttpServletRequest request, @RequestParam String csrf,
            @RequestParam CashbackRefundPolicy.Mode mode) {
        var session = request.getSession(false);
        if (!validCsrf(session, csrf) || !oauth.matchesOrigin(request.isSecure(), request.getServerName(),
                request.getServerPort()) || access.checkOwnSession(session) != CashbackPanelAccess.Decision.ALLOWED) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return save((CashbackOAuth.Installation) session.getAttribute(CashbackPanelAccess.SESSION_KEY),
                mode, CashbackPanelAccess.OWN_PATH);
    }

    private ResponseEntity<Void> save(CashbackOAuth.Installation installation, CashbackRefundPolicy.Mode mode,
            String path) {
        return policies.save(installation, mode)
                ? ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(path)).build()
                : ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    private void addPolicy(Model model, HttpSession session, CashbackOAuth.Installation installation, String path) {
        if (session.getAttribute(POLICY_CSRF) == null) {
            session.setAttribute(POLICY_CSRF, UUID.randomUUID().toString());
        }
        model.addAttribute("refundPolicyCsrf", session.getAttribute(POLICY_CSRF));
        model.addAttribute("refundPolicyPath", path + "/refund-policy");
        model.addAttribute("refundPolicyMode", policies.current(installation));
    }

    private boolean validCsrf(HttpSession session, String csrf) {
        return session != null && csrf.equals(session.getAttribute(POLICY_CSRF));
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
