package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.testsupport.TestRestClients;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.StorefrontCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.HexFormat;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ComplementInstallationsTest {
    private static final String TOKEN_URL = "https://oauth.example.test/token";
    private static final String WEBHOOK_URL = "https://app.example.test/webhooks/complements";
    private final ComplementInstallationRepository repository = mock(ComplementInstallationRepository.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final NuvemshopApiClient api = mock(NuvemshopApiClient.class);
    private final Store identity = new Store();
    private MockRestServiceServer oauth;
    private ComplementInstallations service;

    @BeforeEach
    void setUp() {
        var properties = mock(NuvemshopProperties.class);
        when(properties.clientId()).thenReturn("100");
        when(properties.tokenUrl()).thenReturn(TOKEN_URL);
        when(properties.appBaseUrl()).thenReturn("https://app.example.test");
        var builder = TestRestClients.jackson2Builder();
        oauth = MockRestServiceServer.bindTo(builder).build();
        service = new ComplementInstallations(repository, stores, api, properties, builder,
                mock(StorefrontCache.class), "200", "complements-secret");

        identity.setStoreId(42L);
        identity.setAccessToken("custom-fields-token");
        identity.setScope("write_products");
        when(stores.findByStoreIdForUpdate(42L)).thenReturn(Optional.of(identity));
        when(stores.findByStoreId(42L)).thenReturn(Optional.of(identity));
    }

    @Test
    void installationAndUninstallationKeepTheExistingCustomFieldsCredential() {
        when(api.listWebhooks(any())).thenReturn(JsonNodeFactory.instance.arrayNode());
        expectToken("complements-token", "read_products");

        assertThat(service.install("code")).isEqualTo(42L);
        oauth.verify();
        var saved = ArgumentCaptor.forClass(ComplementInstallation.class);
        verify(repository).save(saved.capture());
        when(repository.findById(42L)).thenReturn(Optional.of(saved.getValue()));
        assertThat(service.store(42L).orElseThrow().getAccessToken()).isEqualTo("complements-token");
        verify(api).createWebhook(argThat(store -> "complements-token".equals(store.getAccessToken())),
                eq("app/uninstalled"), eq(WEBHOOK_URL));

        service.uninstall(42L);
        verify(repository).deleteById(42L);
        verify(stores, never()).save(any());
        assertThat(identity.getAccessToken()).isEqualTo("custom-fields-token");
        assertThat(identity.getUninstalledAt()).isNull();
    }

    @Test
    void reinstallRotatesOnlyTheComplementCredentialWithoutDuplicatingTheWebhook() {
        var webhooks = JsonNodeFactory.instance.arrayNode();
        webhooks.addObject().put("event", "app/uninstalled").put("url", WEBHOOK_URL);
        when(api.listWebhooks(any())).thenReturn(webhooks);
        expectToken("replacement-token", "read_products");

        assertThat(service.install("code")).isEqualTo(42L);

        oauth.verify();
        var saved = ArgumentCaptor.forClass(ComplementInstallation.class);
        verify(repository).save(saved.capture());
        when(repository.findById(42L)).thenReturn(Optional.of(saved.getValue()));
        Store selected = service.store(42L).orElseThrow();
        assertThat(selected.getAccessToken()).isEqualTo("replacement-token");
        assertThat(selected.getScope()).isEqualTo("read_products");
        assertThat(identity.getAccessToken()).isEqualTo("custom-fields-token");
        assertThat(identity.getScope()).isEqualTo("write_products");
        verify(api, never()).createWebhook(any(), anyString(), anyString());
        verify(stores, never()).save(any());
    }

    @Test
    void incompleteOauthResponseLeavesBothExistingCredentialsIntact() {
        var previous = new ComplementInstallation(42L, "previous-token", "read_products");
        when(repository.findById(42L)).thenReturn(Optional.of(previous));
        expectToken("", "write_products");

        assertThatThrownBy(() -> service.install("code"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));

        oauth.verify();
        assertThat(service.store(42L).orElseThrow().getAccessToken()).isEqualTo("previous-token");
        assertThat(identity.getAccessToken()).isEqualTo("custom-fields-token");
        verify(repository, never()).save(any());
        verifyNoInteractions(api);
    }

    @Test
    void onlyAnAuthenticatedComplementWebhookRevokesItsOwnInstallation() throws Exception {
        var controller = new ComplementEntryController(service, new ObjectMapper());
        var own = "{\"store_id\":42,\"event\":\"app/uninstalled\",\"id\":200}";
        var wrongApp = "{\"store_id\":42,\"event\":\"app/uninstalled\",\"id\":100}";
        when(repository.findById(42L))
                .thenReturn(Optional.of(new ComplementInstallation(42L, "complements-token", "read_products")));
        doAnswer(call -> {
            when(repository.findById(42L)).thenReturn(Optional.empty());
            return null;
        }).when(repository).deleteById(42L);

        assertThat(controller.webhook(hmac(own, "nc-secret"), own).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.webhook(hmac(wrongApp, "complements-secret"), wrongApp).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(service.store(42L)).isPresent();
        verify(repository, never()).deleteById(anyLong());

        assertThat(controller.webhook(hmac(own, "complements-secret"), own).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.webhook(hmac(own, "complements-secret"), own).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(service.store(42L)).isEmpty();
        assertThat(identity.getAccessToken()).isEqualTo("custom-fields-token");
        assertThat(identity.getScope()).isEqualTo("write_products");
        assertThat(identity.getUninstalledAt()).isNull();
        verify(repository, times(2)).deleteById(42L);
        verify(stores, never()).save(any());
    }

    private void expectToken(String token, String scope) {
        oauth.expect(requestTo(TOKEN_URL))
                .andExpect(content().string(containsString("client_id=200")))
                .andRespond(withSuccess("""
                        {"user_id":42,"access_token":"%s","scope":"%s"}
                        """.formatted(token, scope), MediaType.APPLICATION_JSON));
    }

    private static String hmac(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(UTF_8)));
    }
}
