package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.LgpdWebhookService;
import br.com.nuvemcustomfields.service.ProductionItemService;
import br.com.nuvemcustomfields.service.WebhookLifecycleService;
import br.com.nuvemcustomfields.service.WebhookSecurityService;
import br.com.nuvemcustomfields.dto.WebhookPayload;
import br.com.nuvemcustomfields.restock.RestockAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WebhookControllerTest {

    private static final String BODY = "{\"store_id\":123,\"customer\":{\"id\":456}}";

    private final WebhookSecurityService securityService = mock(WebhookSecurityService.class);
    private final LgpdWebhookService lgpdWebhookService = mock(LgpdWebhookService.class);
    private final WebhookLifecycleService lifecycle = mock(WebhookLifecycleService.class);
    private final ProductionItemService production = mock(ProductionItemService.class);
    private final RestockAccess restock = mock(RestockAccess.class);
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new WebhookController(
            new ObjectMapper(),
            securityService,
            lifecycle,
            lgpdWebhookService,
            production,
            restock
    )).build();

    @Test
    void erasesStoreAndForwardsCustomerLgpdRoutesWithoutRawPayloadPersistence() throws Exception {
        when(securityService.isValid(BODY, "valid")).thenReturn(true);

        mockMvc.perform(post("/hook/store/redact")
                        .header("x-linkedstore-hmac-sha256", "valid")
                        .contentType("application/json")
                        .content(BODY))
                .andExpect(status().isNoContent());

        verify(lgpdWebhookService).eraseStore(BODY);
        assertForwarded("/hook/customer/redact", "Exclusao dos dados do cliente");
        assertForwarded("/hook/customer/data", "Solicitacao dos dados do cliente");
    }

    @Test
    void rejectsLgpdRequestWithInvalidSignature() throws Exception {
        when(securityService.isValid(BODY, "invalid")).thenReturn(false);

        mockMvc.perform(post("/hook/store/redact")
                        .header("x-linkedstore-hmac-sha256", "invalid")
                        .contentType("application/json")
                        .content(BODY))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(lgpdWebhookService);
    }

    @Test
    void passesOnlyTheOrderFetchedByTheLifecycleToProduction() throws Exception {
        String body = "{\"store_id\":123,\"event\":\"order/updated\",\"id\":41}";
        var payload = new WebhookPayload(123L, "order/updated", 41L);
        var order = new ObjectMapper().createObjectNode().put("id", 41L);
        when(securityService.isValid(body, "valid")).thenReturn(true);
        when(lifecycle.handle(payload)).thenReturn(order);

        mockMvc.perform(post("/webhooks/nuvemshop")
                        .header("x-linkedstore-hmac-sha256", "valid")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isNoContent());

        verify(production).synchronize(123L, order);
    }

    @Test
    void refusesToDispatchUninstallForAnotherApp() throws Exception {
        String body = "{\"store_id\":123,\"event\":\"app/uninstalled\",\"id\":200}";
        when(securityService.isValid(body, "valid")).thenReturn(true);
        when(securityService.matchesApp(200L)).thenReturn(false);

        mockMvc.perform(post("/webhooks/nuvemshop")
                        .header("x-linkedstore-hmac-sha256", "valid")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isForbidden());

        verifyNoInteractions(lifecycle, restock);
    }

    @Test
    void dispatchesSignedLegacyUninstallOnTheNcRoute() throws Exception {
        String body = "{\"store_id\":123,\"event\":\"app/uninstalled\"}";
        when(securityService.isValid(body, "valid")).thenReturn(true);
        when(securityService.matchesApp(null)).thenReturn(true);

        mockMvc.perform(post("/webhooks/nuvemshop")
                        .header("x-linkedstore-hmac-sha256", "valid")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isNoContent());

        var payload = new WebhookPayload(123L, "app/uninstalled", null);
        verify(lifecycle).handle(payload);
        verify(restock).ncEvent(payload);
    }

    private void assertForwarded(String path, String requestType) throws Exception {
        mockMvc.perform(post(path)
                        .header("x-linkedstore-hmac-sha256", "valid")
                        .contentType("application/json")
                        .content(BODY))
                .andExpect(status().isNoContent());

        verify(lgpdWebhookService).forwardToSupport(requestType, BODY);
    }
}
