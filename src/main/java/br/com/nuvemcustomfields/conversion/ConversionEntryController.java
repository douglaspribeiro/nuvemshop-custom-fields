package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.dto.WebhookPayload;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.view.RedirectView;

/**
 * Real-store entry points. Everything answers 404 while the flag is off, the store is not
 * allowlisted, or the separate-app OAuth is not configured.
 */
@Controller
class ConversionEntryController {
    private final ConversionInstallations installations;
    private final StoreRepository stores;
    private final ObjectMapper objectMapper;

    ConversionEntryController(ConversionInstallations installations, StoreRepository stores,
                              ObjectMapper objectMapper) {
        this.installations = installations;
        this.stores = stores;
        this.objectMapper = objectMapper;
    }

    /**
     * Unified-dashboard entry (app-switcher): installed stores go straight to the panel in
     * the same merchant session; stores that have not authorized the separate Partner app
     * yet are sent to its authorization flow.
     */
    @GetMapping("/conversion/enter")
    RedirectView enter(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long storeId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var installation = installations.enterFromDashboard(storeId);
        if (installation.isEmpty()) {
            return new RedirectView(installations.authorizationUrl()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
        }
        ConversionSession.attach(request, storeId, installation.get().id());
        stores.findByStoreId(storeId).ifPresent(store -> request.getSession(false)
                .setAttribute(AppLocaleResolver.SESSION_KEY, StoreLocale.forCountry(store.getStoreCountryCode())));
        return new RedirectView(ConversionEditor.PATH);
    }

    @GetMapping("/conversion/oauth/callback")
    RedirectView callback(@RequestParam String code, HttpServletRequest request) {
        var installation = installations.install(code);
        // Attach to the existing merchant session so the unified dashboard stays signed in.
        ConversionSession.attach(request, installation.storeId(), installation.id());
        stores.findByStoreId(installation.storeId()).ifPresent(store -> request.getSession(false)
                .setAttribute(AppLocaleResolver.SESSION_KEY, StoreLocale.forCountry(store.getStoreCountryCode())));
        return new RedirectView(ConversionEditor.PATH);
    }

    @PostMapping("/webhooks/conversion")
    ResponseEntity<Void> webhook(
            @RequestHeader(name = "x-linkedstore-hmac-sha256", required = false) String signature,
            @RequestBody String body) throws com.fasterxml.jackson.core.JsonProcessingException {
        if (!installations.validWebhook(body, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        var event = objectMapper.readValue(body, WebhookPayload.class);
        if ("app/uninstalled".equals(event.event()) && event.storeId() != null) {
            if (!installations.matchesWebhookApp(event.id())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            installations.uninstall(event.storeId());
        }
        return ResponseEntity.noContent().build();
    }
}
