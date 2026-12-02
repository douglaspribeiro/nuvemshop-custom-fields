package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.dto.NuvemshopTokenResponse;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.StorefrontCache;
import br.com.nuvemcustomfields.service.WebhookSecurityService;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ComplementInstallations {
    public static final String SESSION_KEY = "complementInstallationStoreId";
    public static final String PANEL_PATH = "/admin/apps/complements";

    private final ComplementInstallationRepository installations;
    private final StoreRepository stores;
    private final NuvemshopApiClient api;
    private final NuvemshopProperties nuvemshop;
    private final RestClient client;
    private final StorefrontCache cache;
    private final String clientId;
    private final String clientSecret;

    public ComplementInstallations(ComplementInstallationRepository installations, StoreRepository stores,
            NuvemshopApiClient api, NuvemshopProperties nuvemshop, RestClient.Builder client, StorefrontCache cache,
            @Value("${complements.installation.client-id:}") String clientId,
            @Value("${complements.installation.client-secret:}") String clientSecret) {
        this.installations = installations;
        this.stores = stores;
        this.api = api;
        this.nuvemshop = nuvemshop;
        this.cache = cache;
        this.client = client.build();
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    public static boolean standalone(HttpSession session) {
        return session != null && session.getAttribute(SESSION_KEY) instanceof Long;
    }

    boolean enabled() {
        return !clientId.isBlank() && !clientSecret.isBlank() && !clientId.equals(nuvemshop.clientId());
    }

    Optional<String> authorizationUrl() {
        return enabled() ? Optional.of(nuvemshop.authUrl().replace("{clientId}", clientId)) : Optional.empty();
    }

    @Transactional
    public long install(String code) {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var payload = new LinkedMultiValueMap<String, String>();
        payload.add("client_id", clientId);
        payload.add("client_secret", clientSecret);
        payload.add("grant_type", "authorization_code");
        payload.add("code", code);
        var token = client.post().uri(nuvemshop.tokenUrl()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(payload).retrieve().body(NuvemshopTokenResponse.class);
        if (token == null || token.storeId() == null || token.storeId() <= 0
                || token.accessToken() == null || token.accessToken().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }

        long storeId = token.storeId();
        var existing = stores.findByStoreIdForUpdate(storeId);
        if (stores.isInstallationBlocked(storeId) || existing.filter(ComplementInstallations::blocked).isPresent()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        var credential = new ComplementInstallation(storeId, token.accessToken(), token.scope());
        Store identity = existing.orElseGet(() -> createIdentity(storeId, credential));
        String webhookUrl = nuvemshop.appBaseUrl().replaceFirst("/+$", "") + "/webhooks/complements";
        Store authorized = withCredential(identity, credential);
        var webhooks = api.listWebhooks(authorized);
        boolean registered = webhooks != null && java.util.stream.StreamSupport.stream(webhooks.spliterator(), false)
                .anyMatch(webhook -> "app/uninstalled".equals(webhook.path("event").asText())
                        && webhookUrl.equals(webhook.path("url").asText()));
        if (!registered) api.createWebhook(authorized, "app/uninstalled", webhookUrl);
        installations.save(credential);
        cache.invalidateStoreAfterCommit(storeId);
        return storeId;
    }

    boolean validWebhook(String body, String signature) {
        return enabled() && WebhookSecurityService.isValid(body, signature, clientSecret);
    }

    boolean matchesWebhookApp(Long appId) {
        return WebhookSecurityService.matchesApp(appId, clientId);
    }

    @Transactional
    public void uninstall(long storeId) {
        stores.findByStoreIdForUpdate(storeId).ifPresent(store -> {
            installations.deleteById(storeId);
            cache.invalidateStoreAfterCommit(storeId);
        });
    }

    public Optional<Store> store(long storeId) {
        if (!enabled()) return Optional.empty();
        return installations.findById(storeId).flatMap(credential -> stores.findByStoreId(storeId)
                .filter(store -> !blocked(store))
                .map(store -> withCredential(store, credential)));
    }

    private Store createIdentity(long storeId, ComplementInstallation credential) {
        var identity = new Store();
        identity.setStoreId(storeId);
        identity.setUninstalledAt(java.time.Instant.now());
        var profile = api.getStoreProfile(withCredential(identity, credential));
        identity.setStoreName(profile.name());
        identity.setStoreCountryCode(profile.countryCode());
        identity.setStoreCurrency(profile.currency());
        identity.setStoreEmail(profile.email());
        return stores.saveAndFlush(identity);
    }

    private static boolean blocked(Store store) {
        return store.getAccessBlockedAt() != null || store.isErasurePending();
    }

    private Store withCredential(Store identity, ComplementInstallation credential) {
        var store = new Store();
        store.setStoreId(identity.getStoreId());
        store.setStoreName(identity.getStoreName());
        store.setStoreCountryCode(identity.getStoreCountryCode());
        store.setStoreCurrency(identity.getStoreCurrency());
        store.setAccessToken(credential.accessToken());
        store.setScope(credential.scope());
        return store;
    }
}
