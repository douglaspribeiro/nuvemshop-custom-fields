package br.com.nuvemcustomfields.controller;

import static br.com.nuvemcustomfields.BackofficeTestSession.backofficeAdmin;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.StoreSalesSync;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.StoreSalesSyncRepository;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminStoreConnectionTest {
    private static final long STORE_ID = 9900410L;
    private static final Instant SYNCED_AT = Instant.parse("2026-12-01T10:00:00Z");

    @Autowired StoreRepository stores;
    @Autowired StoreSalesSyncRepository syncs;
    @Autowired PersonalizationRuleRepository rules;
    @Autowired PersonalizationFieldRepository fields;
    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @MockitoBean NuvemshopApiClient api;

    private final MockHttpSession session = new MockHttpSession();

    @BeforeEach
    void prepareStore() {
        var store = new Store();
        store.setStoreId(STORE_ID);
        store.setAccessToken("fixture-token");
        store.setStoreCountryCode("BR");
        store.setScope("read_orders");
        stores.saveAndFlush(store);
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, STORE_ID);
    }

    @ParameterizedTest
    @CsvSource({
            "Unauthorized,401,Reconecte sua loja à Nuvemshop,true",
            "PLATFORM_BLOCKED,402,Acesso suspenso pela Nuvemshop,false",
            "PERMISSION_REQUIRED,403,Atualize a autorização da loja,true"
    })
    void promptsForTheActionMatchingTheNuvemshopResponse(String error, int statusCode, String title,
                                                         boolean reauthorize) throws Exception {
        saveSync(error);
        when(api.listOrdersForSales(any(), eq(1), eq(1), isNull(), isNull(), isNull(), isNull()))
                .thenThrow(new HttpClientErrorException(HttpStatus.valueOf(statusCode)));

        mvc.perform(get("/admin/embedded").session(session)).andExpect(redirectedUrl("/admin"));
        mvc.perform(get("/admin").session(session)).andExpect(redirectedUrl("/admin/reconnect"));
        mvc.perform(get("/admin/reconnect").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString(title)))
                .andExpect(content().string(reauthorize ? containsString("href=\"/admin/reconnect/authorize\" target=\"_top\"")
                        : not(containsString("href=\"/admin/reconnect/authorize\""))));
        assertThat(stores.findActiveByStoreId(STORE_ID)).isPresent();
        assertThat(syncs.findById(STORE_ID).orElseThrow().getLastError()).isEqualTo(error);
    }

    @Test
    void iframeEntryUsesNexoBootstrapEvenWithAnExistingSession() throws Exception {
        mvc.perform(get("/admin/embedded").header("Sec-Fetch-Dest", "iframe").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-mode=\"bootstrap\"")));
    }

    @Test
    void verifiedAccessQueuesSyncAndPreservesTheOrderCheckpoint() throws Exception {
        saveSync("PLATFORM_BLOCKED");
        when(api.listOrdersForSales(any(), eq(1), eq(1), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(JsonNodeFactory.instance.arrayNode());

        mvc.perform(get("/admin/settings/style").session(session)).andExpect(status().isOk());
        em.clear();
        var sync = syncs.findById(STORE_ID).orElseThrow();
        assertThat(sync.getLastError()).isEqualTo(StoreSalesSync.RETRY_PENDING);
        assertThat(sync.getLastAttemptAt()).isNull();
        assertThat(sync.getLastSyncedAt()).isEqualTo(SYNCED_AT);
        assertThat(sync.isComplete()).isTrue();
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk());
    }

    @Test
    void transientErrorsAndOperatorSessionsDoNotRequireReconnection() throws Exception {
        saveSync("HTTP_503");
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk());
        saveSync("AUTH_REQUIRED");
        backofficeAdmin(session);
        BackofficeSessionInterceptor.enterStoreMode(session, (Long) session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY));
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk());
        verifyNoInteractions(api);
    }

    @Test
    void reconnectionStartsOAuthAndRequiresItsStateInTheCallback() throws Exception {
        saveSync("AUTH_REQUIRED");
        var response = mvc.perform(get("/admin/reconnect/authorize").session(session))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        assertThat(response.getRedirectedUrl()).startsWith("https://example.com/auth?state=");
        mvc.perform(get("/oauth/callback").param("code", "unverified-code").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectedOrderSyncCredentialDoesNotHideTheConfiguredStorefrontField() throws Exception {
        saveSync("AUTH_REQUIRED");
        var rule = new PersonalizationRule();
        rule.setStoreId(STORE_ID);
        rule.setProductId(123L);
        rule.setEnabled(true);
        rules.saveAndFlush(rule);
        var field = new PersonalizationField();
        field.setRule(rule);
        field.setLabel("Nome para gravar");
        fields.saveAndFlush(field);
        em.clear();

        mvc.perform(get("/public/stores/{id}/personalization", STORE_ID).param("productId", "123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.fields[0].label").value("Nome para gravar"));
        verifyNoInteractions(api);
    }

    private void saveSync(String error) {
        var sync = new StoreSalesSync(STORE_ID);
        sync.setLastError(error);
        sync.setLastAttemptAt(SYNCED_AT.plusSeconds(300));
        sync.setLastSyncedAt(SYNCED_AT);
        sync.setComplete(true);
        sync.setPersonalizedValueBackfilled(true);
        syncs.saveAndFlush(sync);
    }
}
