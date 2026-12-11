package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.testsupport.TestRestClients;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.StorefrontCache;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ComplementInstallationsTest {
    @Test
    void installationAndUninstallationKeepTheExistingCustomFieldsCredential() {
        var repository = mock(ComplementInstallationRepository.class);
        var stores = mock(StoreRepository.class);
        var api = mock(NuvemshopApiClient.class);
        var cache = mock(StorefrontCache.class);
        var properties = mock(NuvemshopProperties.class);
        var builder = TestRestClients.jackson2Builder();
        var oauth = MockRestServiceServer.bindTo(builder).build();
        var service = new ComplementInstallations(repository, stores, api, properties, builder, cache,
                "complements", "complements-secret");

        var identity = new Store();
        identity.setStoreId(42L);
        identity.setAccessToken("custom-fields-token");
        when(stores.findByStoreIdForUpdate(42L)).thenReturn(Optional.of(identity));
        when(stores.findByStoreId(42L)).thenReturn(Optional.of(identity));
        when(api.listWebhooks(any())).thenReturn(JsonNodeFactory.instance.arrayNode());
        when(properties.clientId()).thenReturn("custom-fields");
        when(properties.tokenUrl()).thenReturn("https://oauth.example.test/token");
        when(properties.appBaseUrl()).thenReturn("https://app.example.test");
        oauth.expect(requestTo("https://oauth.example.test/token"))
                .andExpect(content().string(containsString("client_id=complements")))
                .andRespond(withSuccess("{\"user_id\":42,\"access_token\":\"complements-token\",\"scope\":\"read_products\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(service.install("code")).isEqualTo(42L);
        oauth.verify();
        var saved = ArgumentCaptor.forClass(ComplementInstallation.class);
        verify(repository).save(saved.capture());
        when(repository.findById(42L)).thenReturn(Optional.of(saved.getValue()));
        assertThat(service.store(42L).orElseThrow().getAccessToken()).isEqualTo("complements-token");
        verify(api).createWebhook(argThat(store -> "complements-token".equals(store.getAccessToken())),
                eq("app/uninstalled"), eq("https://app.example.test/webhooks/complements"));

        service.uninstall(42L);
        verify(repository).deleteById(42L);
        verify(stores, never()).save(any());
        assertThat(identity.getAccessToken()).isEqualTo("custom-fields-token");
        assertThat(identity.getUninstalledAt()).isNull();
    }
}
