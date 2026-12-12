package br.com.nuvemcustomfields.controller;

import static br.com.nuvemcustomfields.BackofficeTestSession.backofficeAdmin;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.StoreAdminEmailService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BackofficeStoreEmailPageTest {
    @Autowired MockMvc mvc;
    @Autowired StoreRepository stores;
    @Autowired br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository subscriptions;
    @Autowired br.com.nuvemcustomfields.repository.PlanEventRepository planEvents;
    @Autowired br.com.nuvemcustomfields.service.RenewalFailureEmailService renewalEmails;
    @MockitoBean StoreAdminEmailService emails;
    @MockitoBean NuvemshopApiClient apiClient;

    private void assertNoEmailSent() {
        verify(emails,never()).send(any(),any(),any());
        verify(emails,never()).sendAction(any(),any(),any(),any(),any());
        verify(emails,never()).sendActivation(any(),any(),any(),any(),any(),any(),any());
    }

    @Test void rendersRenewalPreviewAndOnlySendsAfterAnAuthenticatedPost() throws Exception {
        var store = new Store(); store.setStoreId(987654322L); store.setStoreName("Loja Dark Hunter");
        store.setStoreEmail("owner@example.com"); store.setStoreCountryCode("BR");
        stores.saveAndFlush(store);
        var sub = new br.com.nuvemcustomfields.entity.PaymentSubscription();
        sub.setStoreId(store.getStoreId()); sub.setProvider(br.com.nuvemcustomfields.entity.PaymentProviderType.EFI);
        sub.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_ULTRA); sub.setCountryCode("BR");
        sub.setCurrency("BRL"); sub.setAmountValue(new java.math.BigDecimal("59.90"));
        sub.setExternalReference("renewal-test"); sub.setProviderSubscriptionId("renewal-contract");
        sub.setLastPaymentId("renewal-charge"); sub.setLastPaymentStatus("unpaid");
        sub.setStatus(br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus.ERROR);
        subscriptions.saveAndFlush(sub);
        var event = new br.com.nuvemcustomfields.entity.PlanEvent(); event.setStoreId(store.getStoreId());
        event.setFromPlan(br.com.nuvemcustomfields.entity.PlanType.FREE);
        event.setToPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS); event.setSource("EFI_CHECKOUT");
        planEvents.saveAndFlush(event);
        String path = "/backoffice/stores/987654322";
        mvc.perform(post(path + "/payment/renewal-failure-email").param("actionToken", "bad").param("fingerprint", "bad"))
            .andExpect(redirectedUrl("/backoffice/login"));
        var session = new MockHttpSession(); backofficeAdmin(session);
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("Enviar aviso de renovação falhou")))
            .andExpect(content().string(containsString("Reativar meu plano Ultra")))
            .andExpect(content().string(containsString("Confira o telefone do pagador na assinatura vigente")))
            .andExpect(content().string(containsString("id=\"renewal-whatsapp-phone\"")))
            .andExpect(content().string(containsString("/js/renewal-whatsapp.js")))
            .andExpect(content().string(not(containsString("Abrir WhatsApp com mensagem pronta"))));
        when(apiClient.getStoreContactPhones(any(Store.class))).thenReturn(List.of("(11) 98888-8888", "+55 11 3333-3333"));
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
            .andExpect(content().string(not(containsString("https://wa.me/"))))
            .andExpect(content().string(containsString("id=\"renewal-whatsapp-phone\"")));
        sub.capturePayerPhone("+55 (11) 99999-9999");
        subscriptions.saveAndFlush(sub);
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("id=\"renewal-whatsapp-phone\"")))
            .andExpect(content().string(not(containsString("https://wa.me/"))));
        assertNoEmailSent();
        var notice = renewalEmails.preview(store.getStoreId());
        String token = BackofficeRenewalFailureEmailController.token(session, store.getStoreId(), notice.fingerprint());
        mvc.perform(post(path + "/payment/renewal-failure-email").header("Origin", "http://localhost").session(session)
            .param("actionToken", token).param("fingerprint", notice.fingerprint()).param("recipient", "other@example.com"))
            .andExpect(redirectedUrl(path + "#renewal-failure-email")).andExpect(flash().attributeExists("message"));
        verify(emails).sendAction(eq(store.getStoreId()), eq(notice.subject()), eq(notice.body()), eq(notice.actionLabel()), eq(notice.actionUrl()), eq("RENEWAL_FAILURE"), any());
        mvc.perform(post(path + "/payment/renewal-failure-email").session(session)
            .header("Origin", "http://localhost")
            .param("actionToken", token).param("fingerprint", notice.fingerprint())).andExpect(status().isForbidden());
    }

    @Test void rendersFormAndProtectsSendingWithAuthenticationAndToken() throws Exception {
        var store = new Store();
        store.setStoreId(987654321L);
        store.setStoreName("Loja de teste");
        store.setStoreEmail("owner@example.com");
        stores.saveAndFlush(store);
        String path = "/backoffice/stores/987654321";
        mvc.perform(post(path + "/email").param("actionToken", "bad")
                .param("subject", "Aviso").param("body", "Olá"))
                .andExpect(redirectedUrl("/backoffice/login"));
        var session = new MockHttpSession();
        backofficeAdmin(session);
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("owner@example.com")))
                .andExpect(content().string(containsString("name=\"subject\"")))
                .andExpect(model().attributeExists("storeEmailToken"));
        mvc.perform(post(path + "/email").header("Origin", "http://localhost").session(session).param("actionToken", "bad")
                .param("subject", "Aviso").param("body", "Olá")).andExpect(status().isForbidden());
        assertNoEmailSent();
        mvc.perform(post(path + "/email").header("Origin", "http://localhost").session(session)
                .param("actionToken", BackofficeStoreEmailController.token(session))
                .param("subject", "Aviso").param("body", "Olá")
                .param("recipient", "other@example.com"))
                .andExpect(redirectedUrl(path + "#store-email")).andExpect(flash().attributeExists("message"));
        verify(emails).send(987654321L, "Aviso", "Olá");
    }

    @Test void manualPlanOverrideIsShownWithoutCallingThePlanCanceled() throws Exception {
        var store=new Store();store.setStoreId(987654329L);store.setStoreName("Plano manual");
        store.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS);store.setManualPlanOverride(true);stores.saveAndFlush(store);
        var sub=new br.com.nuvemcustomfields.entity.PaymentSubscription();sub.setStoreId(store.getStoreId());
        sub.setProvider(br.com.nuvemcustomfields.entity.PaymentProviderType.CREEM);sub.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS);
        sub.setCountryCode("BR");sub.setCurrency("USD");sub.setAmountValue(java.math.BigDecimal.TEN);
        sub.setExternalReference("manual-view");sub.setProviderSubscriptionId("sub_manual_view");
        sub.setStatus(br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus.CANCELED);sub.setProviderStatus("canceled");subscriptions.saveAndFlush(sub);
        var session=new MockHttpSession();backofficeAdmin(session);
        String html=mvc.perform(get("/backoffice/stores/987654329").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        int start=html.indexOf("<h2>Assinatura externa</h2>");String card=html.substring(start,html.indexOf("</section>",start));
        org.assertj.core.api.Assertions.assertThat(card).contains("Status: <strong>Manual</strong>").doesNotContain("CANCELED","remoto:");
        org.assertj.core.api.Assertions.assertThat(subscriptions.findByStoreId(store.getStoreId()).orElseThrow().getStatus())
                .isEqualTo(br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus.CANCELED);
        assertNoEmailSent();
    }
}
