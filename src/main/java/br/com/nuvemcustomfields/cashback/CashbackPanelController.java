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
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.view.RedirectView;

@Controller
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.panel.enabled"}, havingValue = "true")
class CashbackPanelController {
    private static final String POLICY_CSRF = "cashbackRefundPolicyCsrf";
    private static final String ACTION_TOKEN = "cashbackWidgetActionToken";
    private final CashbackDashboard dashboard;
    private final CashbackPanelAccess access;
    private final StoreRepository stores;
    private final CashbackOAuth oauth;

    private final CashbackRefundPolicy policies;

    private final CashbackOperatorSession operators;
    private final CashbackManualRestorations restorations;

    CashbackPanelController(CashbackPanelAccess access, StoreRepository stores, CashbackOAuth oauth,
            CashbackRefundPolicy policies, CashbackOperatorSession operators, CashbackManualRestorations restorations,
            CashbackDashboard dashboard) {
        this.access = access;
        this.stores = stores;
        this.oauth = oauth;
        this.policies = policies;
        this.operators = operators;
        this.restorations = restorations;
        this.dashboard = dashboard;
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
        return panelView(session, access.installation(store.getStoreId()), response, model);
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
        return panelView(session, ownInstallation(session), response, model);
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

    @PostMapping({CashbackPanelAccess.PATH + "/operator", CashbackPanelAccess.OWN_PATH + "/operator"})
    ResponseEntity<Void> operator(HttpServletRequest request, @RequestParam String csrf,
            @RequestParam String operatorId, @RequestParam String key) {
        var session = request.getSession(false);
        boolean own = ownRoute(request);
        var installation = validCsrf(session, csrf) ? authorizedInstallation(request, own) : null;
        if (installation == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return operators.authenticate(session, installation, operatorId, key)
                ? redirect(own) : redirect(own, "?restoration=login-failed");
    }

    @PostMapping({CashbackPanelAccess.PATH + "/operator/end", CashbackPanelAccess.OWN_PATH + "/operator/end"})
    ResponseEntity<Void> endOperator(HttpServletRequest request, @RequestParam String csrf) {
        var session = request.getSession(false);
        boolean own = ownRoute(request);
        if (!validCsrf(session, csrf) || authorizedInstallation(request, own) == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        operators.end(session);
        return redirect(own);
    }

    @PostMapping({CashbackPanelAccess.PATH + "/restoration", CashbackPanelAccess.OWN_PATH + "/restoration"})
    ResponseEntity<Void> restore(HttpServletRequest request, @RequestParam UUID requestId,
            @RequestParam String token, @RequestParam long order, @RequestParam String reason,
            @RequestParam String amount) {
        boolean own = ownRoute(request);
        var installation = authorizedInstallation(request, own);
        if (installation == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        var authorization = operators.authorization(request.getSession(false), installation);
        if (authorization == null || !authorization.formToken().equals(token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (!amount.matches("[0-9]{1,15}([.,][0-9]{1,4})?") || !restorations.restore(authorization.operator(),
                order, requestId, reason, new BigDecimal(amount.replace(',', '.')))) {
            return redirect(own, "?restoration=unavailable");
        }
        return redirect(own, "?restoration=recorded");
    }

    private boolean ownRoute(HttpServletRequest request) {
        return request.getRequestURI().startsWith(request.getContextPath() + CashbackPanelAccess.OWN_PATH + "/");
    }

    private CashbackOAuth.Installation authorizedInstallation(HttpServletRequest request, boolean own) {
        var session = request.getSession(false);
        if (own) {
            return oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())
                    && access.checkOwnSession(session) == CashbackPanelAccess.Decision.ALLOWED
                    ? (CashbackOAuth.Installation) session.getAttribute(CashbackPanelAccess.SESSION_KEY) : null;
        }
        if (access.check(session) != CashbackPanelAccess.Decision.ALLOWED) {
            return null;
        }
        long storeId = MerchantUiModelInterceptor.storeId(session);
        return stores.findActiveByStoreId(storeId).isPresent() ? access.installation(storeId) : null;
    }

    private static ResponseEntity<Void> redirect(boolean own) {
        return redirect(own, "");
    }

    private static ResponseEntity<Void> redirect(boolean own, String suffix) {
        var path = own ? CashbackPanelAccess.OWN_PATH : CashbackPanelAccess.PATH;
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(path + suffix)).build();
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
        if (installation != null && operators.configured(installation)) {
            model.addAttribute("restorationOperatorPath", path + "/operator");
            var authorization = operators.authorization(session, installation);
            if (authorization != null) {
                model.addAttribute("restorationPath", path + "/restoration");
                model.addAttribute("restorationEndPath", path + "/operator/end");
                model.addAttribute("restorationToken", authorization.formToken());
                model.addAttribute("restorationRequest", UUID.randomUUID());
            }
        }
    }

    private boolean validCsrf(HttpSession session, String csrf) {
        return session != null && csrf.equals(session.getAttribute(POLICY_CSRF));
    }

    @PostMapping(CashbackPanelAccess.PATH + "/widget")
    Object widget(HttpServletRequest request, HttpServletResponse response, Model model, RedirectAttributes redirect,
                  @RequestParam(required = false) String csrf, @RequestParam boolean paused) {
        return updateWidget(request, response, model, redirect, csrf, paused, false);
    }

    @PostMapping(CashbackPanelAccess.OWN_PATH + "/widget")
    Object ownWidget(HttpServletRequest request, HttpServletResponse response, Model model, RedirectAttributes redirect,
                     @RequestParam(required = false) String csrf, @RequestParam boolean paused) {
        return updateWidget(request, response, model, redirect, csrf, paused, true);
    }

    private Object updateWidget(HttpServletRequest request, HttpServletResponse response, Model model,
                                RedirectAttributes redirect, String csrf, boolean paused, boolean own) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var session = request.getSession(false);
        var decision = own ? ownAccess(request) : access.check(session);
        if (own) {
            request.setAttribute(AppLocaleResolver.REQUEST_KEY, StoreLocale.forLanguageHeader(request.getLocale()));
            model.addAttribute("cashbackStandalone", true);
        }
        if (decision != CashbackPanelAccess.Decision.ALLOWED) {
            return unavailable(response, model, decision);
        }
        var scope = own ? ownInstallation(session) : access.installation(MerchantUiModelInterceptor.storeId(session));
        if (!(session.getAttribute(ACTION_TOKEN) instanceof WidgetToken token)
                || !token.scope().equals(scope) || !token.value().equals(csrf)
                || (!own && stores.findActiveByStoreId(scope.storeId()).isEmpty())) {
            return unavailable(response, model, CashbackPanelAccess.Decision.DENIED);
        }
        try {
            if (!dashboard.setPaused(scope, paused)) {
                return unavailable(response, model, CashbackPanelAccess.Decision.DENIED);
            }
        } catch (DataAccessException ex) {
            return unavailable(response, model, CashbackPanelAccess.Decision.UNAVAILABLE);
        }
        redirect.addFlashAttribute("cashbackWidgetSaved", true);
        var view = new RedirectView(own ? CashbackPanelAccess.OWN_PATH : CashbackPanelAccess.PATH, true);
        view.setStatusCode(HttpStatus.SEE_OTHER);
        return view;
    }

    private CashbackPanelAccess.Decision ownAccess(HttpServletRequest request) {
        return oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())
                ? access.checkOwnSession(request.getSession(false)) : CashbackPanelAccess.Decision.DENIED;
    }

    private CashbackOAuth.Installation ownInstallation(HttpSession session) {
        return (CashbackOAuth.Installation) session.getAttribute(CashbackPanelAccess.SESSION_KEY);
    }

    private String panelView(HttpSession session, CashbackOAuth.Installation scope, HttpServletResponse response, Model model) {
        try {
            model.addAttribute("cashbackDashboard", dashboard.load(scope));
        } catch (DataAccessException ex) {
            return unavailable(response, model, CashbackPanelAccess.Decision.UNAVAILABLE);
        }
        var token = session.getAttribute(ACTION_TOKEN) instanceof WidgetToken current && current.scope().equals(scope)
                ? current : new WidgetToken(scope, UUID.randomUUID().toString());
        session.setAttribute(ACTION_TOKEN, token);
        model.addAttribute("cashbackWidgetCsrf", token.value());
        model.addAttribute("newMerchantUi", true);
        model.addAttribute("cashbackPanelVisible", true);
        return "cashback/panel";
    }

    private record WidgetToken(CashbackOAuth.Installation scope, String value) {}

    private String unavailable(HttpServletResponse response, Model model, CashbackPanelAccess.Decision decision) {
        boolean temporary = decision == CashbackPanelAccess.Decision.UNAVAILABLE;
        response.setStatus(temporary ? HttpServletResponse.SC_SERVICE_UNAVAILABLE : HttpServletResponse.SC_FORBIDDEN);
        model.addAttribute("cashbackPanelTemporary", temporary);
        return "cashback/unavailable";
    }
}
