package br.com.nuvemcustomfields.payment;

import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.DefaultUriBuilderFactory;

@Component
public class EfiRecurringPixClient {
    public static final int MONTHLY_DEBITS = 24;
    private static final String LIST_PATH = "/v1/pagamentos-recorrentes/pix";
    static final int MAX_LIST_PAGES = 50;
    static final Duration PARTICIPANTS_CACHE_TTL = Duration.ofMinutes(20);
    private static final long TOKEN_SAFETY_MARGIN_SECONDS = 60L;
    private static final long DEFAULT_TOKEN_TTL_SECONDS = 300L;

    @ConfigurationProperties("payments.efi.open-finance")
    public record Settings(boolean enabled, String clientId, String clientSecret, String certificate,
                           String beneficiaryKey, String cityCode, Boolean sandbox) {
        public boolean ready() {
            return enabled && sandbox != null && filled(clientId) && filled(clientSecret) && filled(certificate)
                    && filled(beneficiaryKey) && cityCode != null && cityCode.matches("[0-9]{7}");
        }
        private static boolean filled(String value) { return value != null && !value.isBlank(); }
        @Override public String toString() { return "Efí Open Finance"; }
    }

    public record Consent(String paymentId, URI redirect) {}

    public static final class RequestRejected extends PaymentGatewayException {
        RequestRejected() { super("A Efí recusou o agendamento. Confira os dados antes de tentar novamente."); }
    }

    public static final class PaymentNotFound extends PaymentGatewayException {
        public PaymentNotFound() { super("A Efí não encontrou o pagamento Pix."); }
    }

    private record CachedToken(String accessToken, Instant expiresAt) {
        boolean validAt(Instant now) { return accessToken != null && !accessToken.isBlank() && now.isBefore(expiresAt); }
    }

    private record CachedParticipants(JsonNode data, Instant expiresAt) {
        boolean validAt(Instant now) { return data != null && now.isBefore(expiresAt); }
    }

    private final Settings settings;
    private final ObjectMapper mapper;
    private final FeatureAccessProperties features;
    private final StoreRepository stores;
    private final Clock clock;
    private final DefaultUriBuilderFactory uris;
    private final RestClient injectedClient;

    private final Object clientLock = new Object();
    private volatile RestClient cachedClient;
    private volatile String cachedClientKey;

    private final Object tokenLock = new Object();
    private volatile CachedToken cachedToken;

    private final Object participantsLock = new Object();
    private volatile CachedParticipants cachedParticipants;

    @Autowired
    public EfiRecurringPixClient(Settings settings, ObjectMapper mapper, FeatureAccessProperties features,
                                StoreRepository stores) {
        this(settings, mapper, features, stores, null, Clock.systemUTC());
    }

    public EfiRecurringPixClient(Settings settings, ObjectMapper mapper, FeatureAccessProperties features) {
        this(settings, mapper, features, null);
    }

    EfiRecurringPixClient(Settings settings, ObjectMapper mapper, FeatureAccessProperties features,
                          RestClient restClient, Clock clock) {
        this(settings, mapper, features, null, restClient, clock);
    }

    private EfiRecurringPixClient(Settings settings, ObjectMapper mapper, FeatureAccessProperties features,
                                  StoreRepository stores, RestClient restClient, Clock clock) {
        this.settings = settings;
        this.uris = new DefaultUriBuilderFactory(Boolean.TRUE.equals(settings.sandbox())
                ? "https://openfinance-h.api.efipay.com.br" : "https://openfinance.api.efipay.com.br");
        this.mapper = mapper;
        this.features = features;
        this.stores = stores;
        this.injectedClient = restClient;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public Consent start(Long storeId, UUID requestId, String cpf, String participant, BigDecimal amount,
                         LocalDate firstDebit) {
        boolean allowed = features.allows(storeId, FeatureAccessProperties.Feature.SCHEDULED_PIX)
                || (storeId != null && storeId > 0 && features.scheduledPixGlobalBr() && stores != null
                    && stores.findByStoreId(storeId).map(features::allowsScheduledPix).orElse(false));
        if (!allowed)
            throw new PaymentGatewayException("Pix agendado indisponível para esta loja.");
        if (amount.signum() <= 0 || !cpf.matches("[0-9]{11}"))
            throw new IllegalArgumentException("Dados do agendamento inválidos.");
        var schedule = Map.of("tipo", "mensal", "dataInicio", firstDebit.toString(),
                "diaDoMes", firstDebit.getDayOfMonth(), "quantidade", MONTHLY_DEBITS);
        var payment = Map.of("valor", amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString(),
                "codigoCidadeIBGE", settings.cityCode(), "idProprio", requestId.toString(), "recorrencia", schedule);
        var result = call(HttpMethod.POST, uris.expand(LIST_PATH), Map.of(
                "pagador", Map.of("cpf", cpf, "idParticipante", participant),
                "favorecido", Map.of("chave", settings.beneficiaryKey()), "pagamento", payment), requestId);
        String id = result.path("identificadorPagamento").asText("");
        URI redirect = URI.create(result.path("redirectURI").asText(""));
        if (id.isBlank() || !"https".equalsIgnoreCase(redirect.getScheme()) || redirect.getHost() == null
                || redirect.getUserInfo() != null) throw new PaymentGatewayException("Resposta de consentimento inválida.");
        return new Consent(id, redirect);
    }

    public JsonNode list(LocalDate start, LocalDate end) {
        ArrayNode all = mapper.createArrayNode();
        Set<String> seenKeys = new HashSet<>();
        Set<URI> visited = new HashSet<>();
        URI next = uris.expand(LIST_PATH + "?inicio={inicio}&fim={fim}", start.toString(), end.toString());
        for (int page = 0; page < MAX_LIST_PAGES && visited.add(next); page++) {
            JsonNode response;
            try {
                response = call(HttpMethod.GET, next, Map.of(), null);
            } catch (PaymentNotFound ex) {
                if (page == 0) throw ex;
                throw new PaymentGatewayException("A Efí não confirmou a paginação da consulta Pix.");
            }

            JsonNode items = response.path("pagamentos");
            if (!items.isArray()) {
                throw new PaymentGatewayException("Resposta de consulta Pix inválida.");
            }
            for (JsonNode item : items) {
                String dedupKey = item.path("identificadorPagamento").asText("");
                if (dedupKey.isBlank()) {
                    dedupKey = item.path("idProprio").asText("");
                }
                if (dedupKey.isBlank() || seenKeys.add(dedupKey)) {
                    all.add(item);
                }
            }

            JsonNode cursor = response.path("proximo");
            if (cursor.isMissingNode() || cursor.isNull()) return all;
            next = nextListPage(cursor.asText(""));
        }
        throw new PaymentGatewayException("A Efí não confirmou a paginação da consulta Pix.");
    }

    private URI nextListPage(String link) {
        URI endpoint = uris.expand(LIST_PATH);
        URI next;
        try {
            next = endpoint.resolve(URI.create(link));
        } catch (IllegalArgumentException ex) {
            throw new PaymentGatewayException("Link de paginação da Efí inválido.");
        }
        // O exemplo da Efí também devolve /pagamentos/pix no link da listagem recorrente.
        if (!endpoint.getScheme().equalsIgnoreCase(next.getScheme())
                || !endpoint.getAuthority().equalsIgnoreCase(next.getAuthority())
                || next.getRawPath() == null
                || !Set.of(LIST_PATH, "/pagamentos-recorrentes/pix", "/pagamentos/pix").contains(next.getRawPath())
                || next.getRawQuery() == null || next.getRawQuery().isBlank() || next.getRawFragment() != null) {
            throw new PaymentGatewayException("Link de paginação da Efí inválido.");
        }
        return URI.create(endpoint + "?" + next.getRawQuery());
    }

    public JsonNode participants() {
        Instant now = clock.instant();
        CachedParticipants current = cachedParticipants;
        if (current != null && current.validAt(now)) {
            return current.data();
        }
        synchronized (participantsLock) {
            now = clock.instant();
            current = cachedParticipants;
            if (current != null && current.validAt(now)) {
                return current.data();
            }
            JsonNode loaded = call(HttpMethod.GET, uris.expand("/v1/participantes?modalidade=pagamentos"), Map.of(), null);
            cachedParticipants = new CachedParticipants(loaded, now.plus(PARTICIPANTS_CACHE_TTL));
            return loaded;
        }
    }

    public JsonNode cancel(String paymentId) {
        return call(HttpMethod.PATCH, uris.expand(LIST_PATH + "/{id}/cancelar", paymentId), Map.of(), null);
    }

    private RestClient restClient() throws Exception {
        if (injectedClient != null) {
            return injectedClient;
        }
        String key = Objects.toString(settings.certificate(), "") + "|" + Boolean.TRUE.equals(settings.sandbox());
        RestClient client = cachedClient;
        if (client != null && key.equals(cachedClientKey)) {
            return client;
        }
        synchronized (clientLock) {
            client = cachedClient;
            if (client != null && key.equals(cachedClientKey)) {
                return client;
            }
            var keys = KeyStore.getInstance("PKCS12");
            try (var input = Files.newInputStream(Path.of(settings.certificate()))) {
                keys.load(input, new char[0]);
            }
            var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            km.init(keys, new char[0]);
            var tls = SSLContext.getInstance("TLS");
            tls.init(km.getKeyManagers(), null, null);
            var http = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(10)).build();
            var factory = new JdkClientHttpRequestFactory(http);
            factory.setReadTimeout(Duration.ofSeconds(20));
            client = RestClient.builder()
                    .requestFactory(factory)
                    .uriBuilderFactory(uris)
                    .build();
            cachedClient = client;
            cachedClientKey = key;
            return client;
        }
    }

    private String accessToken(RestClient api, boolean forceRefresh) throws Exception {
        Instant now = clock.instant();
        CachedToken current = cachedToken;
        if (!forceRefresh && current != null && current.validAt(now)) {
            return current.accessToken();
        }
        synchronized (tokenLock) {
            now = clock.instant();
            current = cachedToken;
            if (!forceRefresh && current != null && current.validAt(now)) {
                return current.accessToken();
            }
            JsonNode response = mapper.readTree(api.post().uri("/v1/oauth/token")
                    .headers(h -> h.setBasicAuth(settings.clientId(), settings.clientSecret()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("grant_type", "client_credentials"))
                    .retrieve()
                    .body(String.class));
            String token = response.required("access_token").asText();
            long expiresIn = response.path("expires_in").asLong(DEFAULT_TOKEN_TTL_SECONDS);
            long effectiveTtl = Math.max(10L, expiresIn - TOKEN_SAFETY_MARGIN_SECONDS);
            cachedToken = new CachedToken(token, now.plusSeconds(effectiveTtl));
            return token;
        }
    }

    private JsonNode call(HttpMethod method, URI uri, Map<String, Object> body, UUID requestId) {
        if (!settings.ready()) throw new PaymentGatewayException("Open Finance indisponível.");
        try {
            RestClient api = restClient();
            try {
                return executeWithToken(api, accessToken(api, false), method, uri, body, requestId);
            } catch (HttpClientErrorException.Unauthorized unauthorized) {
                return executeWithToken(api, accessToken(api, true), method, uri, body, requestId);
            }
        } catch (HttpClientErrorException ex) {
            if (method == HttpMethod.POST && Set.of(400, 401, 403, 422).contains(ex.getStatusCode().value())) {
                throw new RequestRejected();
            }
            throw new PaymentGatewayException("A Efí não confirmou a operação Pix.");
        } catch (PaymentGatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new PaymentGatewayException("A Efí não confirmou a operação Pix.");
        }
    }

    private JsonNode executeWithToken(RestClient api, String token, HttpMethod method, URI uri,
                                      Map<String, Object> body, UUID requestId) throws Exception {
        var request = api.method(method).uri(uri).headers(h -> h.setBearerAuth(token));
        if (requestId != null) request.header("x-idempotency-key", requestId.toString());
        if (!body.isEmpty()) request.contentType(MediaType.APPLICATION_JSON).body(body);
        try {
            return mapper.readTree(request.retrieve().body(String.class));
        } catch (HttpClientErrorException.NotFound ex) {
            if ((method == HttpMethod.PATCH || (method == HttpMethod.GET && LIST_PATH.equals(uri.getPath())))
                    && paymentNotFound(ex)) {
                throw new PaymentNotFound();
            }
            throw ex;
        }
    }

    private boolean paymentNotFound(HttpClientErrorException.NotFound ex) {
        try {
            return "pagamento_nao_encontrado".equals(
                    mapper.readTree(ex.getResponseBodyAsByteArray()).path("nome").asText());
        } catch (java.io.IOException ignored) {
            return false;
        }
    }
}
