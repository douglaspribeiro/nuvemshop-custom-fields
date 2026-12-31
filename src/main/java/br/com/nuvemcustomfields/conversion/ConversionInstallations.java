package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.dto.NuvemshopTokenResponse;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.WebhookSecurityService;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/**
 * Installation lifecycle for a real store. The Vitrine is a separate Partner app with its
 * own OAuth credential, operated from the same dashboard: the app-switcher entry attaches
 * the conversion grant to the merchant session when installed, and sends the merchant to
 * the Partner authorization when not. Everything is fail-closed behind the flag +
 * allowlist, and inert until {@code conversion.oauth.*} holds credentials distinct from
 * the main app (Partner registration is João's step).
 */
@Service
public class ConversionInstallations {
    private final ConversionAccess access;
    private final StoreRepository stores;
    private final ConversionInstallationRepository installations;
    private final ConversionCampaigns campaigns;
    private final ConversionCatalog catalog;
    private final ConversionScriptInstaller scripts;
    private final NuvemshopApiClient api;
    private final NuvemshopProperties nuvemshop;
    private final RestClient client;

    ConversionInstallations(ConversionAccess access, StoreRepository stores,
                            ConversionInstallationRepository installations, ConversionCampaigns campaigns,
                            ConversionCatalog catalog, ConversionScriptInstaller scripts,
                            NuvemshopApiClient api, NuvemshopProperties nuvemshop, RestClient.Builder client) {
        this.access = access;
        this.stores = stores;
        this.installations = installations;
        this.campaigns = campaigns;
        this.catalog = catalog;
        this.scripts = scripts;
        this.api = api;
        this.nuvemshop = nuvemshop;
        this.client = client.build();
    }

    /** App-switcher discovery: only an allowlisted store with the flag on sees the Vitrine. */
    public boolean panelVisible(long storeId) {
        return access.realStoreEnabled(storeId);
    }

    public java.util.Optional<Long> conversionSessionStoreId(jakarta.servlet.http.HttpSession session) {
        return ConversionSession.storeId(session);
    }

    boolean oauthEnabled() {
        var oauth = access.properties().oauth();
        return access.oauthConfigured() && !oauth.clientId().equals(nuvemshop.clientId());
    }

    /** Partner authorization URL for the separate app; empty while OAuth is not configured. */
    java.util.Optional<String> authorizationUrl() {
        return oauthEnabled()
                ? java.util.Optional.of(nuvemshop.authUrl().replace("{clientId}",
                        access.properties().oauth().clientId()))
                : java.util.Optional.empty();
    }

    boolean installed(long storeId) {
        return installations.findByStoreId(storeId)
                .filter(installation -> installation.active() && installation.hasOwnCredential())
                .isPresent();
    }

    /**
     * Unified-dashboard entry: the installed installation, or empty when the merchant still
     * has to authorize the separate app in the Partner flow.
     */
    @Transactional
    java.util.Optional<ConversionInstallation> enterFromDashboard(long storeId) {
        if (!access.realStoreEnabled(storeId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var installation = installations.findByStoreId(storeId)
                .filter(candidate -> candidate.active() && candidate.hasOwnCredential())
                .orElse(null);
        if (installation == null) {
            if (!oauthEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            return java.util.Optional.empty();
        }
        catalog.credentialStore(storeId).ifPresent(scripts::associate);
        return java.util.Optional.of(installation);
    }

    /** Separate-app OAuth callback. The allowlist is checked before anything is persisted. */
    @Transactional
    ConversionInstallation install(String code) {
        if (!oauthEnabled() || code == null || code.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var oauth = access.properties().oauth();
        var payload = new LinkedMultiValueMap<String, String>();
        payload.add("client_id", oauth.clientId());
        payload.add("client_secret", oauth.clientSecret());
        payload.add("grant_type", "authorization_code");
        payload.add("code", code);
        var token = client.post().uri(nuvemshop.tokenUrl()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(payload).retrieve().body(NuvemshopTokenResponse.class);
        if (token == null || token.storeId() == null || token.storeId() <= 0
                || token.accessToken() == null || token.accessToken().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
        long storeId = token.storeId();
        if (!access.realStoreEnabled(storeId) || !scopesSatisfied(token.scope())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var existing = stores.findByStoreIdForUpdate(storeId);
        if (stores.isInstallationBlocked(storeId)
                || existing.filter(store -> store.getAccessBlockedAt() != null || store.isErasurePending()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        Store identity = existing.orElseGet(() -> createIdentity(storeId, token));
        var authorized = ConversionCatalog.copy(identity, token.accessToken(), token.scope());
        registerUninstallWebhook(authorized);
        var zone = zoneFor(identity.getStoreCountryCode());
        var installation = installations.findByStoreId(storeId).orElseGet(() ->
                installations.save(new ConversionInstallation(storeId, zone)));
        installation.install(token.accessToken(), token.scope(), zone);
        scripts.associate(authorized);
        return installation;
    }

    boolean validWebhook(String body, String signature) {
        return oauthEnabled()
                && WebhookSecurityService.isValid(body, signature, access.properties().oauth().clientSecret());
    }

    boolean matchesWebhookApp(Long appId) {
        return WebhookSecurityService.matchesApp(appId, access.properties().oauth().clientId());
    }

    /** app/uninstalled of the separate app: drop script, credential and serving at once. */
    @Transactional
    void uninstall(long storeId) {
        catalog.credentialStore(storeId).ifPresent(scripts::dissociate);
        campaigns.uninstall(storeId);
        catalog.invalidate(storeId);
    }

    private boolean scopesSatisfied(String granted) {
        String expected = access.properties().oauth().expectedScopes();
        if (expected == null || expected.isBlank()) return true;
        Set<String> grantedScopes = granted == null ? Set.of()
                : Arrays.stream(granted.split("[,\\s]+")).filter(scope -> !scope.isBlank())
                        .collect(Collectors.toSet());
        return Arrays.stream(expected.split("[,\\s]+")).filter(scope -> !scope.isBlank())
                .allMatch(grantedScopes::contains);
    }

    private void registerUninstallWebhook(Store authorized) {
        String webhookUrl = nuvemshop.appBaseUrl().replaceFirst("/+$", "") + "/webhooks/conversion";
        var webhooks = api.listWebhooks(authorized);
        boolean registered = webhooks != null && java.util.stream.StreamSupport
                .stream(webhooks.spliterator(), false)
                .anyMatch(webhook -> "app/uninstalled".equals(webhook.path("event").asText())
                        && webhookUrl.equals(webhook.path("url").asText()));
        if (!registered) api.createWebhook(authorized, "app/uninstalled", webhookUrl);
    }

    private Store createIdentity(long storeId, NuvemshopTokenResponse token) {
        var identity = new Store();
        identity.setStoreId(storeId);
        // Identity only: this store did not install the main app.
        identity.setUninstalledAt(Instant.now());
        var profile = api.getStoreProfile(ConversionCatalog.copy(identity, token.accessToken(), token.scope()));
        identity.setStoreName(profile.name());
        identity.setStoreCountryCode(profile.countryCode());
        identity.setStoreCurrency(profile.currency());
        identity.setStoreEmail(profile.email());
        return stores.saveAndFlush(identity);
    }

    /** Country default until the store timezone is available from the platform profile. */
    static ZoneId zoneFor(String countryCode) {
        return switch (countryCode == null ? "" : countryCode.strip().toUpperCase()) {
            case "BR" -> ZoneId.of("America/Sao_Paulo");
            case "AR" -> ZoneId.of("America/Argentina/Buenos_Aires");
            case "MX" -> ZoneId.of("America/Mexico_City");
            case "CL" -> ZoneId.of("America/Santiago");
            case "CO" -> ZoneId.of("America/Bogota");
            case "PE" -> ZoneId.of("America/Lima");
            case "UY" -> ZoneId.of("America/Montevideo");
            default -> ZoneId.of("UTC");
        };
    }
}
