package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.NuvemshopAuthService;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.view.RedirectView;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.util.Base64;

@Controller
public class AuthController {

    private static final Logger LOGGER = LoggerFactory.getLogger(AuthController.class);

    private static final String OAUTH_STATE_SESSION_KEY = "oauthState";
    private static final String OAUTH_RECONNECT_STORE = "oauthReconnectStoreId";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final NuvemshopAuthService authService;

    public AuthController(NuvemshopAuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/")
    public String root() {
        LOGGER.debug("public.landing.open");
        return "public/landing";
    }

    @GetMapping("/install")
    public RedirectView install(HttpSession session) {
        session.removeAttribute(OAUTH_RECONNECT_STORE);
        return authorize(session);
    }

    @GetMapping(AdminStoreConnectionController.PATH + "/authorize")
    public RedirectView reconnect(HttpSession session) {
        Long storeId = (Long) session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        session.setAttribute(OAUTH_RECONNECT_STORE, storeId);
        return authorize(session);
    }

    private RedirectView authorize(HttpSession session) {
        byte[] stateBytes = new byte[24];
        SECURE_RANDOM.nextBytes(stateBytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes);
        session.setAttribute(OAUTH_STATE_SESSION_KEY, state);
        LOGGER.info("auth.install.start session_id={} state_created=true", session.getId());
        return new RedirectView(authService.buildAuthorizationUrl(state));
    }

    @GetMapping("/oauth/callback")
    public RedirectView callback(@RequestParam String code, @RequestParam(required = false) String state, HttpSession session) {
        Object expectedState = session.getAttribute(OAUTH_STATE_SESSION_KEY);
        Long reconnectStoreId = (Long) session.getAttribute(OAUTH_RECONNECT_STORE);
        LOGGER.info(
                "auth.callback.received session_id={} state_present={} expected_state_present={} code_present={}",
                session.getId(),
                state != null && !state.isBlank(),
                expectedState != null,
                code != null && !code.isBlank()
        );
        boolean stateReturned = state != null && !state.isBlank();
        if (reconnectStoreId != null && (!stateReturned || !state.equals(expectedState))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Autorização de reconexão inválida.");
        }
        // Só rejeitamos state divergente. Instalação iniciada pelo admin da loja
        // (/apps/{app_id}/authorize) não carrega o nosso state, e um oauthState antigo na
        // sessão nao pode derrubar esse fluxo — era o que levava o revisor à tela de erro.
        if (expectedState != null && stateReturned && !expectedState.equals(state)) {
            LOGGER.warn("auth.callback.invalid_state session_id={}", session.getId());
            throw new IllegalArgumentException("Estado OAuth invalido.");
        }
        if (expectedState == null) {
            LOGGER.warn("auth.callback.stateless session_id={}", session.getId());
        } else {
            if (!stateReturned) {
                LOGGER.warn("auth.callback.state_not_returned session_id={}", session.getId());
            }
            session.removeAttribute(OAUTH_STATE_SESSION_KEY);
        }
        session.removeAttribute(OAUTH_RECONNECT_STORE);
        Store store = reconnectStoreId == null ? authService.exchangeCodeAndUpsertStore(code)
                : authService.exchangeCodeAndReconnectStore(code, reconnectStoreId);
        session.removeAttribute(ComplementInstallations.SESSION_KEY);
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, store.getStoreId());
        LOGGER.info("auth.callback.done session_id={} store_id={}", session.getId(), store.getStoreId());
        return new RedirectView(OrderFilesLinkController.afterAuthentication(session,store.getStoreId()));
    }
}
