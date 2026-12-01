package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.NuvemshopTokenResponse;
import br.com.nuvemcustomfields.dto.StoreProfile;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.server.ResponseStatusException;

import java.util.regex.Pattern;

@Service
public class NuvemshopAuthService {

    private static final Logger LOGGER = LoggerFactory.getLogger(NuvemshopAuthService.class);
    private static final Pattern ACCESS_TOKEN_PATTERN = Pattern.compile("(\"access_token\"\\s*:\\s*\")[^\"]+(\")");
    private static final Pattern CLIENT_SECRET_PATTERN = Pattern.compile("(\"client_secret\"\\s*:\\s*\")[^\"]+(\")");

    private final NuvemshopProperties properties;
    private final StoreRepository storeRepository;
    private final NuvemshopApiClient apiClient;
    private final WebhookRegistrationService webhookRegistrationService;
    private final ScriptInstallService scriptInstallService;
    private final IntegrationLogService integrationLogService;
    private final RestClient restClient;
    private final WinbackTrackingService winbackTracking;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NuvemshopAuthService(
            NuvemshopProperties properties,
            StoreRepository storeRepository,
            NuvemshopApiClient apiClient,
            WebhookRegistrationService webhookRegistrationService,
            ScriptInstallService scriptInstallService,
            IntegrationLogService integrationLogService,
            RestClient.Builder builder,
            WinbackTrackingService winbackTracking
    ) {
        this.properties = properties;
        this.storeRepository = storeRepository;
        this.apiClient = apiClient;
        this.webhookRegistrationService = webhookRegistrationService;
        this.scriptInstallService = scriptInstallService;
        this.integrationLogService = integrationLogService;
        this.restClient = builder.defaultHeader("User-Agent", properties.userAgent()).build();
        this.winbackTracking = winbackTracking;
    }

    public String buildAuthorizationUrl(String state) {
        String authorizeUrl = properties.authUrl().replace("{clientId}", properties.clientId());
        LOGGER.info(
                "nuvemshop.oauth.authorization_url.build auth_url={} client_id_present={} redirect_uri={} app_base_url={} scopes={}",
                properties.authUrl(),
                !properties.clientId().isBlank(),
                properties.redirectUri(),
                properties.appBaseUrl(),
                properties.scopes()
        );
        return UriComponentsBuilder.fromUriString(authorizeUrl)
                .queryParam("state", state)
                .build()
                .toUriString();
    }

    private NuvemshopTokenResponse exchangeCode(String code) {
        LOGGER.info("nuvemshop.oauth.exchange.start code_present={}", code != null && !code.isBlank());
        MultiValueMap<String, String> payload = new LinkedMultiValueMap<>();
        payload.add("client_id", properties.clientId());
        payload.add("client_secret", properties.clientSecret());
        payload.add("grant_type", "authorization_code");
        payload.add("code", code);

        NuvemshopTokenResponse token;
        try {
            String responseBody = restClient.post()
                    .uri(properties.tokenUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .body(payload)
                    .retrieve()
                    .body(String.class);
            token = parseTokenResponse(responseBody);
        } catch (RestClientResponseException ex) {
            LOGGER.error(
                    "nuvemshop.oauth.exchange.error status={} response_body={}",
                    ex.getStatusCode(),
                    sanitizeForLog(ex.getResponseBodyAsString()),
                    ex
            );
            throw ex;
        } catch (RuntimeException ex) {
            LOGGER.error("nuvemshop.oauth.exchange.error message={}", ex.getMessage(), ex);
            throw ex;
        }

        if (token == null || token.storeId() == null || token.accessToken() == null || token.accessToken().isBlank()) {
            LOGGER.error("nuvemshop.oauth.exchange.incomplete_token token_present={} store_id_present={}", token != null, token != null && token.storeId() != null);
            throw new IllegalStateException("OAuth da Nuvemshop retornou token incompleto.");
        }

        LOGGER.info("nuvemshop.oauth.exchange.done store_id={} scope={}", token.storeId(), token.scope());
        return token;
    }

    @Transactional
    public Store exchangeCodeAndReconnectStore(String code, Long expectedStoreId) {
        Store store = storeRepository.findActiveByStoreIdForUpdate(expectedStoreId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "A loja não está ativa."));
        if (storeRepository.isInstallationBlocked(expectedStoreId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A loja não está autorizada.");
        }
        NuvemshopTokenResponse token = exchangeCode(code);
        if (!expectedStoreId.equals(token.storeId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Autorize o acesso usando a loja original.");
        }
        loadAuthorizedProfile(token);
        store.setAccessToken(token.accessToken());
        store.setScope(token.scope());
        LOGGER.info("nuvemshop.oauth.reconnected store_id={}", expectedStoreId);
        return storeRepository.save(store);
    }

    @Transactional
    public Store exchangeCodeAndUpsertStore(String code) {
        NuvemshopTokenResponse token = exchangeCode(code);
        Store store = storeRepository.findByStoreIdForUpdate(token.storeId()).orElseGet(Store::new);
        if (storeRepository.isInstallationBlocked(token.storeId()) || store.getAccessBlockedAt() != null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    "Esta loja não está autorizada a utilizar o aplicativo.");
        }
        boolean erasureCancelled = store.isErasurePending();
        StoreProfile profile = loadAuthorizedProfile(token);
        store.setStoreId(token.storeId());
        store.setAccessToken(token.accessToken());
        store.setScope(token.scope());
        boolean profileLoaded = profile != null;
        if (profileLoaded) {
            store.setStoreName(profile.name());
            store.setStoreCountryCode(profile.countryCode());
            store.setStoreCurrency(profile.currency());
            store.setStoreEmail(profile.email());
        }
        logStoreLocale(store, profileLoaded);
        store.setUninstalledAt(null);
        store.setErasureRequestedAt(null);
        store.setBillingSuspended(false);
        store.setDepartureCounted(false);
        store.setDepartureReason(null);
        store.setDepartureJustification(null);
        Store saved = storeRepository.save(store);
        winbackTracking.reinstalled(saved.getStoreId());
        try {
            webhookRegistrationService.registerRequiredWebhooks(saved);
        } catch (RestClientException ex) {
            LOGGER.warn("nuvemshop.oauth.webhook_registration.failed store_id={} error={}",
                    saved.getStoreId(), ex.getClass().getSimpleName());
        }
        try {
            scriptInstallService.installPersonalizerScript(saved);
        } catch (RuntimeException ex) {
            LOGGER.error("nuvemshop.oauth.script_install.failed store_id={} message={}", saved.getStoreId(), ex.getMessage(), ex);
            integrationLogService.warn(saved.getStoreId(), "script.install.failed", "Falha ao instalar script na vitrine: " + ex.getMessage());
        }
        integrationLogService.info(saved.getStoreId(), "oauth.installed", "Loja instalada ou reconectada via OAuth.");
        if (erasureCancelled) integrationLogService.info(saved.getStoreId(), "lgpd.erasure_cancelled_by_reinstallation",
                "Pendência de exclusão cancelada após nova autorização OAuth da loja.");
        integrationLogService.info(
                saved.getStoreId(),
                "store.locale.resolved",
                localeAuditMessage(saved, profileLoaded)
        );
        LOGGER.info("nuvemshop.oauth.installation.done store_id={}", saved.getStoreId());
        return saved;
    }

    private StoreProfile loadAuthorizedProfile(NuvemshopTokenResponse token) {
        // The store lock keeps a delayed OAuth callback from overwriting an accepted token.
        // The provider can issue another token before a callback without a known store can acquire that lock.
        Store candidate = new Store();
        candidate.setStoreId(token.storeId());
        candidate.setAccessToken(token.accessToken());
        try {
            return apiClient.getStoreProfile(candidate);
        } catch (RuntimeException ex) {
            if (ex instanceof RestClientResponseException response && response.getStatusCode().value() == 401) {
                LOGGER.warn("nuvemshop.oauth.token_rejected store_id={}", token.storeId());
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A Nuvemshop recusou a nova credencial.");
            }
            LOGGER.warn("nuvemshop.oauth.store_profile.unavailable store_id={} error={}",
                    token.storeId(), ex.getClass().getSimpleName());
            return null;
        }
    }

    private NuvemshopTokenResponse parseTokenResponse(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            LOGGER.error("nuvemshop.oauth.exchange.empty_response");
            throw new IllegalStateException("OAuth da Nuvemshop retornou resposta vazia.");
        }
        try {
            return objectMapper.readValue(responseBody, NuvemshopTokenResponse.class);
        } catch (JsonProcessingException ex) {
            LOGGER.error("nuvemshop.oauth.exchange.invalid_json response_body={}", sanitizeForLog(responseBody), ex);
            throw new IllegalStateException("OAuth da Nuvemshop retornou resposta invalida.", ex);
        }
    }

    private String sanitizeForLog(String value) {
        if (value == null) {
            return null;
        }
        String sanitized = ACCESS_TOKEN_PATTERN.matcher(value).replaceAll("$1***$2");
        sanitized = CLIENT_SECRET_PATTERN.matcher(sanitized).replaceAll("$1***$2");
        return sanitized.length() > 500 ? sanitized.substring(0, 500) : sanitized;
    }

    /**
     * Registra em que idioma a loja vai ver o app e de onde essa decisao veio. Pais ausente
     * cai em pt-BR silenciosamente, e essa e a linha que explica um "por que apareceu em
     * portugues" meses depois.
     */
    private void logStoreLocale(Store store, boolean profileLoaded) {
        LOGGER.info(
                "nuvemshop.oauth.store_locale store_id={} country={} currency={} locale={} profile_loaded={} source={}",
                store.getStoreId(),
                store.getStoreCountryCode(),
                store.getStoreCurrency(),
                StoreLocale.forCountry(store.getStoreCountryCode()).toLanguageTag(),
                profileLoaded,
                profileLoaded ? "get_store" : "fallback"
        );
    }

    private String localeAuditMessage(Store store, boolean profileLoaded) {
        String country = store.getStoreCountryCode();
        String locale = StoreLocale.forCountry(country).toLanguageTag();
        if (country == null || country.isBlank()) {
            return "Pais da loja indisponivel"
                    + (profileLoaded ? " na resposta de GET /store" : " (GET /store falhou)")
                    + ": idioma do app em " + locale + " por padrao.";
        }
        return "Pais da loja " + country + " (GET /store): idioma do app em " + locale + ".";
    }
}
