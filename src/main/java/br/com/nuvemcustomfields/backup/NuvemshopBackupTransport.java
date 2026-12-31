package br.com.nuvemcustomfields.backup;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Real HTTP transport bound to one store installation, reusing the app's auth header,
 * user-agent and timeout posture. Read-only in this milestone. 429 becomes a typed
 * {@link NuvemshopBackupPlatform.Throttled} with Retry-After; 401/403/404 become
 * {@link NuvemshopBackupPlatform.Forbidden} so capture can declare partial coverage
 * instead of failing silently. Response bodies are never logged (catalog content and
 * coupon codes are merchant secrets).
 */
@Component
public class NuvemshopBackupTransport {

    private final NuvemshopProperties properties;
    private final RestClient restClient;
    private final BackupProperties backup;
    private final BackupRateLimiter rateLimiter;

    public NuvemshopBackupTransport(NuvemshopProperties properties, RestClient.Builder builder,
                                    BackupProperties backup,
                                    @org.springframework.beans.factory.annotation.Value(
                                            "${nuvemshop.api.read-timeout-ms:10000}") int readTimeout) {
        this.properties = properties;
        this.backup = backup;
        this.rateLimiter = new BackupRateLimiter(backup.capture().requestsPerSecondPerStore());
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(java.net.http.HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofMillis(readTimeout));
        this.restClient = builder.clone().requestFactory(factory)
                .defaultHeader("User-Agent", properties.userAgent()).build();
    }

    /** Platform adapter for one store; scopes come from the installation record. */
    public NuvemshopBackupPlatform platformFor(Store store) {
        Set<String> scopes = store.getScope() == null ? Set.of()
                : Arrays.stream(store.getScope().split("[,\\s]+"))
                        .map(String::strip).filter(s -> !s.isBlank()).collect(Collectors.toSet());
        var installation = new BackupPlatform.Installation("nuvemshop", "nuvemcustomfields",
                String.valueOf(store.getStoreId()), "current",
                store.getStoreCountryCode() == null ? "BR" : store.getStoreCountryCode());
        long storeId = store.getStoreId();
        return new NuvemshopBackupPlatform(installation, store.isActive(), scopes,
                transportFor(store), backup.capture().pageSize(), backup.storage().maxMediaBytes(),
                () -> rateLimiter.acquire(storeId));
    }

    NuvemshopBackupPlatform.Transport transportFor(Store store) {
        return new NuvemshopBackupPlatform.Transport() {
            @Override
            public Response get(String path, int page, int perPage) {
                URI uri = UriComponentsBuilder.fromUriString(properties.apiBaseUrl())
                        .path("/v1/{storeId}" + path)
                        .queryParam("page", page)
                        .queryParam("per_page", perPage)
                        .encode().buildAndExpand(store.getStoreId()).toUri();
                try {
                    ResponseEntity<JsonNode> response = restClient.get().uri(uri)
                            .header("Authentication", "bearer " + store.getAccessToken())
                            .retrieve().toEntity(JsonNode.class);
                    return new Response(response.getBody(),
                            nextPage(response.getHeaders(), page, perPage, response.getBody()));
                } catch (HttpClientErrorException.TooManyRequests throttled) {
                    throw new NuvemshopBackupPlatform.Throttled(retryAfter(throttled));
                } catch (HttpClientErrorException failure) {
                    throw new NuvemshopBackupPlatform.Forbidden(
                            "backup API refused read: HTTP " + failure.getStatusCode().value());
                }
            }

            @Override
            public byte[] getBytes(URI url, long maxBytes) {
                byte[] bytes = restClient.get().uri(url).retrieve().body(byte[].class);
                if (bytes != null && bytes.length > maxBytes) {
                    throw new IllegalStateException("backup media exceeds size limit");
                }
                return bytes;
            }
        };
    }

    /** Next page from Link rel="next" when present, else a full page implies another. */
    static String nextPage(HttpHeaders headers, int page, int perPage, JsonNode body) {
        String link = headers == null ? null : headers.getFirst("Link");
        if (link != null) {
            for (String part : link.split(",")) {
                if (part.contains("rel=\"next\"")) {
                    var matcher = java.util.regex.Pattern.compile("[?&]page=(\\d+)").matcher(part);
                    if (matcher.find()) return matcher.group(1);
                    return String.valueOf(page + 1);
                }
            }
            return null;
        }
        if (body != null && body.isArray() && body.size() >= perPage) {
            return String.valueOf(page + 1);
        }
        return null;
    }

    private static Duration retryAfter(HttpClientErrorException failure) {
        String header = failure.getResponseHeaders() == null
                ? null : failure.getResponseHeaders().getFirst("Retry-After");
        if (header != null) {
            try {
                return Duration.ofSeconds(Long.parseLong(header.strip()));
            } catch (NumberFormatException ignored) {
                // HTTP-date form: fall through to the default pause.
            }
        }
        return Duration.ofSeconds(60);
    }
}
