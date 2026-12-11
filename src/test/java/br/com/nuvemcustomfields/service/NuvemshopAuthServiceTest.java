package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.testsupport.TestRestClients;
import br.com.nuvemcustomfields.dto.StoreProfile;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.POST;

class NuvemshopAuthServiceTest {

    @Test
    void buildsAuthorizationUrlWithRequiredOAuthParameters() {
        NuvemshopProperties properties = new NuvemshopProperties(
                "client-123",
                "secret",
                "https://app.example.com/oauth/callback",
                "https://www.tiendanube.com/apps/{clientId}/authorize",
                "https://www.tiendanube.com/apps/authorize/token",
                "https://api.tiendanube.com",
                "https://app.example.com",
                "read_products,read_orders,write_scripts,read_scripts,billing,read_store",
                "NuvemCustomFields tests",
                "",
                "",
                ""
        );

        NuvemshopAuthService service = new NuvemshopAuthService(
                properties,
                mock(StoreRepository.class),
                mock(NuvemshopApiClient.class),
                mock(WebhookRegistrationService.class),
                mock(ScriptInstallService.class),
                mock(IntegrationLogService.class),
                TestRestClients.jackson2Builder(), mock(WinbackTrackingService.class)
        );

        assertThat(service.buildAuthorizationUrl("csrf-code"))
                .isEqualTo("https://www.tiendanube.com/apps/client-123/authorize?state=csrf-code");
    }

    @Test
    void exchangesCodeUsingFormUrlEncodedPayload() {
        exchangeAndVerify(false);
    }

    @Test
    void reinstallationCancelsPendingErasureAndReactivatesTheExistingStore() {
        exchangeAndVerify(true);
    }

    @ParameterizedTest
    @ValueSource(longs = {987L, 123L})
    void reconnectionUpdatesCredentialsOnlyForTheOriginalStore(long storeId) {
        var properties = new NuvemshopProperties("client-123", "secret", "https://app.example.com/oauth/callback",
                "https://www.tiendanube.com/apps/{clientId}/authorize", "https://www.tiendanube.com/apps/authorize/token",
                "https://api.tiendanube.com", "https://app.example.com", "read_orders", "NuvemCustomFields tests",
                "", "", "");
        var builder = TestRestClients.jackson2Builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var stores = mock(StoreRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var webhooks = mock(WebhookRegistrationService.class);
        var scripts = mock(ScriptInstallService.class);
        var winback = mock(WinbackTrackingService.class);
        var service = new NuvemshopAuthService(properties, stores, api, webhooks, scripts,
                mock(IntegrationLogService.class), builder, winback);
        var existing = new Store();
        existing.setStoreId(storeId);
        existing.setAccessToken("old-token");
        existing.setBillingSuspended(true);
        when(stores.findActiveByStoreIdForUpdate(storeId)).thenReturn(Optional.of(existing));
        when(stores.save(existing)).thenReturn(existing);
        server.expect(requestTo(properties.tokenUrl())).andExpect(method(POST))
                .andExpect(request -> verify(stores).findActiveByStoreIdForUpdate(storeId))
                .andRespond(withSuccess("""
                        {"access_token":"new-token","scope":"read_orders","user_id":987}
                        """, MediaType.APPLICATION_JSON));

        if (storeId == 987L) {
            var reconnected = service.exchangeCodeAndReconnectStore("oauth-code", storeId);
            assertThat(reconnected.getAccessToken()).isEqualTo("new-token");
            assertThat(reconnected.getScope()).isEqualTo("read_orders");
            assertThat(reconnected.isBillingSuspended()).isTrue();
        } else {
            assertThatThrownBy(() -> service.exchangeCodeAndReconnectStore("oauth-code", storeId))
                    .isInstanceOf(ResponseStatusException.class);
            assertThat(existing.getAccessToken()).isEqualTo("old-token");
            verify(stores, never()).save(any());
            verifyNoInteractions(api);
        }
        verifyNoInteractions(webhooks, scripts, winback);
        server.verify();
    }

    @Test
    void delayedCallbackCannotReplaceTheTokenThatIsAlreadyActive() {
        var properties = new NuvemshopProperties("client-123", "secret", "https://app.example.com/oauth/callback",
                "https://www.tiendanube.com/apps/{clientId}/authorize", "https://www.tiendanube.com/apps/authorize/token",
                "https://api.tiendanube.com", "https://app.example.com", "read_orders", "NuvemCustomFields tests",
                "", "", "");
        var builder = TestRestClients.jackson2Builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var stores = mock(StoreRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var webhooks = mock(WebhookRegistrationService.class);
        var service = new NuvemshopAuthService(properties, stores, api, webhooks, mock(ScriptInstallService.class),
                mock(IntegrationLogService.class), builder, mock(WinbackTrackingService.class));
        var store = new Store();
        store.setStoreId(987L);
        store.setAccessToken("current-token");
        when(stores.findByStoreIdForUpdate(987L)).thenReturn(Optional.of(store));
        when(api.getStoreProfile(any())).thenAnswer(call -> {
            assertThat(call.<Store>getArgument(0).getAccessToken()).isEqualTo("superseded-token");
            throw new HttpClientErrorException(HttpStatus.UNAUTHORIZED);
        });
        server.expect(requestTo(properties.tokenUrl())).andExpect(method(POST)).andRespond(withSuccess("""
                {"access_token":"superseded-token","scope":"read_orders","user_id":987}
                """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.exchangeCodeAndUpsertStore("delayed-code"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(store.getAccessToken()).isEqualTo("current-token");
        verify(stores, never()).save(any());
        verifyNoInteractions(webhooks);
        server.verify();
    }

    private void exchangeAndVerify(boolean pendingErasure) {
        exchangeAndVerify(pendingErasure, false);
    }

    @Test void rejectsBlockedInstallationBeforeSavingOrRegisteringIntegrations() { exchangeAndVerify(true, true); }
    @Test void rejectsBlockedIdentityEvenAfterItsStoreDataWasErased() { exchangeAndVerify(false, true); }

    private void exchangeAndVerify(boolean pendingErasure, boolean blocked) {
        NuvemshopProperties properties = new NuvemshopProperties(
                "client-123",
                "secret",
                "https://app.example.com/oauth/callback",
                "https://www.tiendanube.com/apps/{clientId}/authorize",
                "https://www.tiendanube.com/apps/authorize/token",
                "https://api.tiendanube.com",
                "https://app.example.com",
                "read_products",
                "NuvemCustomFields tests",
                "",
                "",
                ""
        );
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        StoreRepository storeRepository = mock(StoreRepository.class);
        WebhookRegistrationService webhookRegistrationService = mock(WebhookRegistrationService.class);
        ScriptInstallService scriptInstallService = mock(ScriptInstallService.class);
        IntegrationLogService integrationLogService = mock(IntegrationLogService.class);
        NuvemshopApiClient apiClient = mock(NuvemshopApiClient.class);

        Store existing=new Store(); existing.setStoreId(987L);
        if(pendingErasure) {
            existing.setUninstalledAt(java.time.Instant.parse("2026-10-02T12:00:00Z"));
            existing.setErasureRequestedAt(java.time.Instant.parse("2026-10-02T12:00:00Z"));
            existing.setDepartureCounted(true); existing.setBillingSuspended(true);
        }
        when(storeRepository.findByStoreIdForUpdate(987L)).thenReturn(pendingErasure?Optional.of(existing):Optional.empty());
        when(storeRepository.isInstallationBlocked(987L)).thenReturn(blocked);
        when(storeRepository.save(any(Store.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(apiClient.getStoreProfile(any(Store.class))).thenReturn(new StoreProfile("Loja Teste", "MX", "MXN", "owner@example.com"));

        MultiValueMap<String, String> expectedForm = new LinkedMultiValueMap<>();
        expectedForm.add("client_id", "client-123");
        expectedForm.add("client_secret", "secret");
        expectedForm.add("grant_type", "authorization_code");
        expectedForm.add("code", "oauth-code");

        server.expect(requestTo("https://www.tiendanube.com/apps/authorize/token"))
                .andExpect(method(POST))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formData(expectedForm))
                .andRespond(withSuccess(
                        "{\"access_token\":\"token-123\",\"token_type\":\"bearer\",\"scope\":\"read_products\",\"user_id\":987}",
                        MediaType.TEXT_HTML
                ));

        NuvemshopAuthService service = new NuvemshopAuthService(
                properties,
                storeRepository,
                apiClient,
                webhookRegistrationService,
                scriptInstallService,
                integrationLogService,
                builder, mock(WinbackTrackingService.class)
        );

        if (blocked) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.exchangeCodeAndUpsertStore("oauth-code"))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .satisfies(ex -> assertThat(((org.springframework.web.server.ResponseStatusException) ex).getStatusCode().value()).isEqualTo(403));
            org.mockito.Mockito.verify(storeRepository, org.mockito.Mockito.never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(apiClient, webhookRegistrationService, scriptInstallService, integrationLogService);
            server.verify();
            return;
        }
        Store store = service.exchangeCodeAndUpsertStore("oauth-code");

        assertThat(store.getStoreId()).isEqualTo(987L);
        assertThat(store.getStoreName()).isEqualTo("Loja Teste");
        assertThat(store.getStoreCountryCode()).isEqualTo("MX");
        assertThat(store.getStoreCurrency()).isEqualTo("MXN");
        assertThat(store.getAccessToken()).isEqualTo("token-123");
        assertThat(store.isActive()).isTrue();
        assertThat(store.getErasureRequestedAt()).isNull();
        assertThat(store.getUninstalledAt()).isNull();
        assertThat(store.isBillingSuspended()).isFalse();
        assertThat(store.isDepartureCounted()).isFalse();
        if(pendingErasure) {
            assertThat(store).isSameAs(existing);
            verify(integrationLogService).info(987L,"lgpd.erasure_cancelled_by_reinstallation",
                    "Pendência de exclusão cancelada após nova autorização OAuth da loja.");
        }
        verify(webhookRegistrationService).registerRequiredWebhooks(store);
        verify(scriptInstallService).installPersonalizerScript(store);
        verify(integrationLogService).info(987L, "oauth.installed", "Loja instalada ou reconectada via OAuth.");
        verify(integrationLogService).info(
                987L,
                "store.locale.resolved",
                "Pais da loja MX (GET /store): idioma do app em es."
        );
        server.verify();
    }

    /**
     * Sem o pais o app cai em pt-BR sem avisar ninguem — foi exatamente a classe de defeito
     * que a Nuvemshop apontou. O registro precisa dizer que o idioma veio do padrao.
     */
    @Test
    void auditsLanguageFallbackWhenStoreProfileIsUnavailable() {
        NuvemshopProperties properties = new NuvemshopProperties(
                "client-123",
                "secret",
                "https://app.example.com/oauth/callback",
                "https://www.tiendanube.com/apps/{clientId}/authorize",
                "https://www.tiendanube.com/apps/authorize/token",
                "https://api.tiendanube.com",
                "https://app.example.com",
                "read_products",
                "NuvemCustomFields tests",
                "",
                "",
                ""
        );
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        StoreRepository storeRepository = mock(StoreRepository.class);
        IntegrationLogService integrationLogService = mock(IntegrationLogService.class);
        NuvemshopApiClient apiClient = mock(NuvemshopApiClient.class);

        when(storeRepository.findByStoreIdForUpdate(987L)).thenReturn(Optional.empty());
        when(storeRepository.save(any(Store.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(apiClient.getStoreProfile(any(Store.class))).thenThrow(new IllegalStateException("503"));

        server.expect(requestTo("https://www.tiendanube.com/apps/authorize/token"))
                .andExpect(method(POST))
                .andRespond(withSuccess(
                        "{\"access_token\":\"token-123\",\"token_type\":\"bearer\",\"scope\":\"read_products\",\"user_id\":987}",
                        MediaType.TEXT_HTML
                ));

        NuvemshopAuthService service = new NuvemshopAuthService(
                properties,
                storeRepository,
                apiClient,
                mock(WebhookRegistrationService.class),
                mock(ScriptInstallService.class),
                integrationLogService,
                builder, mock(WinbackTrackingService.class)
        );

        service.exchangeCodeAndUpsertStore("oauth-code");

        verify(integrationLogService).info(
                987L,
                "store.locale.resolved",
                "Pais da loja indisponivel (GET /store falhou): idioma do app em pt-BR por padrao."
        );
        server.verify();
    }
}
