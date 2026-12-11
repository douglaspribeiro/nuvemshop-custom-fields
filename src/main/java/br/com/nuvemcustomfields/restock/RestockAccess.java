package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.service.NexoSessionTokenService;
import br.com.nuvemcustomfields.dto.WebhookPayload;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.dto.NuvemshopTokenResponse;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.WebhookSecurityService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RestockAccess {
    public static final String SESSION = "restockStore";
    private final JdbcTemplate db;
    private final StoreRepository stores;
    private final NuvemshopApiClient api;
    private final NuvemshopProperties properties;
    private final RestClient client;
    private final String clientId, secret;
    private final FeatureAccessProperties features;

    public RestockAccess(JdbcTemplate db, StoreRepository stores, NuvemshopApiClient api, NuvemshopProperties properties,
            RestClient.Builder client, @Value("${restock.client-id:}") String clientId,
            @Value("${restock.client-secret:}") String secret, FeatureAccessProperties features) {
        this.db = db;
        this.stores = stores;
        this.api = api;
        this.properties = properties;
        this.client = client.build();
        this.clientId = clientId;
        this.secret = secret;
        this.features = features;
    }

    boolean configured() { return !secret.isBlank() && !clientId.isBlank() && !clientId.equals(properties.clientId()); }
    String authorize() {
        if (!configured()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return properties.authUrl().replace("{clientId}", clientId);
    }
    String clientId() { return clientId; }
    long verifySession(String token, NexoSessionTokenService nexo) {
        if (!configured()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        try {
            long id = nexo.requireAppStoreId(token,secret);
            if (standalone(id).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            return id;
        } catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED); }
    }
    boolean signed(String body, String signature) { return configured() && WebhookSecurityService.isValid(body, signature, secret); }
    Optional<Store> pilot(long id) {
        return features.allows(id, FeatureAccessProperties.Feature.RESTOCK) ? stores.findActiveByStoreId(id).filter(RestockAccess::permitted) : Optional.empty();
    }
    public Optional<Store> standalone(long id) {
        if (!configured()) return Optional.empty();
        return db.query("select access_token, scope from restock_installations where store_id=?", (r,n) ->
                credential(id, r.getString(1), r.getString(2)), id).stream().findFirst()
                .filter(s -> stores.findByStoreId(id).filter(RestockAccess::permitted).isPresent());
    }
    public Optional<Store> store(long id) { return pilot(id).or(() -> standalone(id)); }
    public boolean installed(long storeId) {
        return configured() && Boolean.TRUE.equals(db.queryForObject(
                "select exists(select 1 from restock_installations where store_id=?)",Boolean.class,storeId));
    }
    boolean mayOpenFromNc(long id) {
        return stores.findActiveByStoreId(id).filter(RestockAccess::permitted).isPresent() && store(id).isPresent();
    }
    private static boolean permitted(Store s) { return s.getAccessBlockedAt() == null && !s.isErasurePending(); }
    private static Store credential(long id, String token, String scope) {
        Store s = new Store();
        s.setStoreId(id);
        s.setAccessToken(token);
        s.setScope(scope);
        return s;
    }

    @Transactional
    public long install(String code) {
        authorize();
        var form = new LinkedMultiValueMap<String,String>();
        form.add("client_id",clientId);
        form.add("client_secret",secret);
        form.add("grant_type","authorization_code");
        form.add("code",code);
        var token = client.post().uri(properties.tokenUrl()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve().body(NuvemshopTokenResponse.class);
        if (token == null || token.storeId() == null || token.storeId() <= 0 || token.accessToken() == null || token.accessToken().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        long id = token.storeId();
        var identity = stores.findByStoreIdForUpdate(id);
        if (stores.isInstallationBlocked(id) || identity.filter(s -> !permitted(s)).isPresent())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var auth = credential(id,token.accessToken(),token.scope());
        if (identity.isEmpty()) {
            var profile = api.getStoreProfile(auth);
            var s = new Store();
            s.setStoreId(id);
            s.setUninstalledAt(Instant.now());
            s.setStoreName(profile.name());
            s.setStoreCountryCode(profile.countryCode());
            s.setStoreCurrency(profile.currency());
            s.setStoreEmail(profile.email());
            stores.saveAndFlush(s);
        }
        var hooks = api.listWebhooks(auth);
        String url = properties.appBaseUrl().replaceFirst("/+$","") + "/webhooks/restock";
        for (String event : List.of("app/uninstalled","product/updated","product/deleted")) {
            boolean exists = hooks != null && java.util.stream.StreamSupport.stream(hooks.spliterator(),false)
                    .anyMatch(h -> event.equals(h.path("event").asText()) && url.equals(h.path("url").asText()));
            if (!exists) api.createWebhook(auth,event,url);
        }
        db.update("""
                insert into restock_installations(store_id,access_token,scope) values(?,?,?)
                on duplicate key update access_token=values(access_token),scope=values(scope)
                """,id,token.accessToken(),token.scope());
        return id;
    }

    public void catalogEvent(WebhookPayload event) {
        if (event.id()!=null && ("product/updated".equals(event.event()) || "product/deleted".equals(event.event())))
            db.update("update restock_requests set next_check=current_timestamp where store_id=? and product_id=? and active=1",
                    event.storeId(),event.id());
    }

    @Transactional
    public void ncEvent(WebhookPayload event) {
        if (event.storeId()==null || !features.allows(event.storeId(),FeatureAccessProperties.Feature.RESTOCK)) return;
        if ("app/uninstalled".equals(event.event())) {
            stores.findByStoreIdForUpdate(event.storeId());
            if (!installed(event.storeId()) && pilot(event.storeId()).isEmpty())
                db.update("delete from restock_requests where store_id=?",event.storeId());
        } else catalogEvent(event);
    }

    @Transactional
    public void uninstall(long id) {
        stores.findByStoreIdForUpdate(id);
        db.update("delete from restock_installations where store_id=?",id);
        if (pilot(id).isEmpty()) db.update("delete from restock_requests where store_id=?",id);
    }
}
