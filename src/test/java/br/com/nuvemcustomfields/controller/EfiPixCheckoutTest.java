package br.com.nuvemcustomfields.controller;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.payment.*;
import br.com.nuvemcustomfields.repository.*;
import br.com.nuvemcustomfields.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"features.allowed=91771:scheduled-pix","features.scheduled-pix-global-br=false",
        "payments.efi.open-finance.enabled=true","payments.efi.open-finance.webhook-secret=local-pix-test",
        "payments.efi.open-finance.client-id=test","payments.efi.open-finance.client-secret=test",
        "payments.efi.open-finance.certificate=test","payments.efi.open-finance.sandbox=true",
        "payments.efi.open-finance.city-code=1234567","payments.efi.open-finance.beneficiary-key=test"})
@AutoConfigureMockMvc
class EfiPixCheckoutTest {
    @Autowired MockMvc mvc;
    @Autowired StoreRepository stores;
    @Autowired PaymentSubscriptionRepository subscriptions;
    @Autowired EfiScheduledPixGateway pix;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired DataSource dataSource;
    @Autowired PaymentSubscriptionService billing;
    @Autowired FeatureFlagRepository featureFlags;
    @MockitoBean PaymentGatewayRouter router;
    @MockitoBean EfiGateway card;
    @MockitoBean EfiRecurringPixClient client;

    @BeforeEach
    void ensurePixSchemaAndClean() {
        var flag = new FeatureFlag();
        flag.setKey(SCHEDULED_PIX_ENROLLMENT.key());
        flag.setEnabled(true);
        featureFlags.saveAndFlush(flag);
        try {
            db.queryForList("select 1 from efi_pix_recurrences where 1=0");
        } catch (Exception missing) {
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V92__efi_open_finance_recurrences.sql"))
                    .execute(dataSource);
        }
        db.update("delete from efi_pix_debits");
        db.update("delete from efi_pix_recurrences where store_id in (91771, 91772)");
        subscriptions.findByStoreId(91771L).ifPresent(subscriptions::delete);
        subscriptions.findByStoreId(91772L).ifPresent(subscriptions::delete);
        subscriptions.flush();
        stores.findByStoreId(91771L).ifPresent(stores::delete);
        stores.findByStoreId(91772L).ifPresent(stores::delete);
        stores.flush();
    }

    @Test
    void allowsOnlyReleasedStoreAndActivatesOnConfirmedDebit() throws Exception {
        var amount=new BigDecimal("19.99");
        var session=merchant(91771);
        when(card.provider()).thenReturn(PaymentProviderType.EFI);
        when(card.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        when(card.supports(any())).thenReturn(true);
        when(card.planAvailable(any(), any())).thenReturn(true);
        when(router.configured(PaymentProviderType.EFI_PIX)).thenReturn(true);
        when(card.amount(any(PlanType.class))).thenReturn(amount);
        when(router.forStore(any())).thenReturn(Optional.of(card));
        when(router.requireForStore(any())).thenReturn(card);
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(pix);
        var json=new ObjectMapper();
        UUID bank=UUID.randomUUID();
        var banks=json.createObjectNode();
        banks.putArray("participantes").addObject().put("identificador",bank.toString()).put("nome","Banco de teste");
        when(client.participants()).thenReturn(banks);
        var denied=merchant(91772);
        // Global enrollment is BR-only: a non-BR store must not see or open Pix checkout.
        stores.findByStoreId(91772L).ifPresent(store -> { store.setStoreCountryCode("AR"); stores.saveAndFlush(store); });
        mvc.perform(get("/admin/billing/pay").param("plan","PREMIUM").session(denied)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Pagar com Pix agendado"))));
        mvc.perform(get("/admin/billing/pay").param("plan","PREMIUM").session(session)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Pagar com Pix agendado")));
        mvc.perform(get("/admin/billing/pay/pix").param("plan","PREMIUM").session(denied)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/billing/pay/pix").param("plan","PREMIUM").session(session)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Banco de teste")));
        UUID attempt=checkoutForm(session).attempt();
        when(client.start(eq(91771L),eq(attempt),eq("12345678901"),eq(bank.toString()),eq(amount),any()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:test",URI.create("https://bank.example/consent")));
        mvc.perform(post("/admin/billing/pay/pix").session(session).param("plan","PREMIUM").param("token",checkoutForm(session).csrf().toString())
                .param("bank",bank.toString()).param("cpf","123.456.789-01").param("amount","19.99"))
                .andExpect(redirectedUrl("https://bank.example/consent"));
        assertThat(subscriptions.findByStoreId(91771L).orElseThrow().isAccessActive()).isFalse();
        var list=json.createArrayNode();
        var contract=list.addObject().put("idProprio",attempt.toString()).put("identificadorPagamento","urn:efi:test").put("valor","19.99").put("status","ativa");
        when(client.list(any(),any())).thenReturn(list);
        mvc.perform(get("/admin/billing").session(session).param("identificadorPagamento", "urn:efi:test"))
                .andExpect(status().isOk());
        assertThat(subscriptions.findByStoreId(91771L).orElseThrow().isAccessActive()).isFalse();
        var provisional = stores.findByStoreId(91771L).orElseThrow();
        assertThat(provisional.getEffectivePlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(provisional.getPlan()).isEqualTo(PlanType.FREE);
        assertThat(provisional.getPixProvisionalUntil()).isEqualTo(LocalDate.now(EfiScheduledPixGateway.ZONE)
                .plusDays(2).atStartOfDay(EfiScheduledPixGateway.ZONE).toInstant());
        db.update("update efi_pix_recurrences set first_debit=? where request_id=?",
                LocalDate.now(EfiScheduledPixGateway.ZONE).minusDays(1),attempt.toString());
        assertThat(billing.reconcile(91771L).getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(stores.findByStoreId(91771L).orElseThrow().getEffectivePlan()).isEqualTo(PlanType.FREE);
        contract.putArray("recorrencias").addObject().put("dataOperacao",LocalDate.now(EfiScheduledPixGateway.ZONE).toString()).put("endToEndId","payment").put("status","aceito");
        mvc.perform(post("/prod/webhooks/efi-open-finance").param("hmac", "local-pix-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tipo":"recorrencia","identificadorPagamento":"urn:efi:test","status":"ativa"}
                                """))
                .andExpect(status().isNoContent());
        var active = subscriptions.findByStoreId(91771L).orElseThrow();
        assertThat(active.isAccessActive()).isTrue();
        assertThat(active.getLastPaymentId()).isEqualTo("payment");
        when(client.cancel("urn:efi:test")).thenAnswer(call -> contract.put("status","cancelada"));
        billing.cancel(91771L);
        verify(client).cancel("urn:efi:test");
        assertThat(billing.reconcile(91771L).getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(stores.findByStoreId(91771L).orElseThrow().getEffectivePlan()).isEqualTo(PlanType.PREMIUM);
    }

    @Test
    void abandonedPendingPixExpiresAllowsSwitchingPlanBankCpfCardAndRejectsUnavailablePlan() throws Exception {
        var amount = new BigDecimal("19.99");
        var ultraAmount = new BigDecimal("59.90");
        var session = merchant(91771);
        when(card.provider()).thenReturn(PaymentProviderType.EFI);
        when(card.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        when(card.supports(any())).thenReturn(true);
        when(card.configured()).thenReturn(true);
        when(card.planAvailable(any(), eq(PlanType.PREMIUM))).thenReturn(true);
        when(card.planAvailable(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(false);
        when(card.amount(PlanType.PREMIUM)).thenReturn(amount);
        when(card.amount(PlanType.PREMIUM_ULTRA)).thenReturn(ultraAmount);
        when(router.forStore(any())).thenReturn(Optional.of(card));
        when(router.requireForStore(any())).thenReturn(card);
        when(router.configured(PaymentProviderType.EFI_PIX)).thenReturn(true);
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(pix);

        var json = new ObjectMapper();
        UUID bank1 = UUID.randomUUID();
        UUID bank2 = UUID.randomUUID();
        var banks = json.createObjectNode();
        banks.putArray("participantes")
                .addObject().put("identificador", bank1.toString()).put("nome", "Banco A");
        when(client.participants()).thenReturn(banks);
        when(client.list(any(), any())).thenReturn(json.createArrayNode());

        // Unavailable plan (PREMIUM_ULTRA paused) is rejected on Pix checkout
        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM_ULTRA").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("error"));

        // Start attempt 1 for PREMIUM
        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        UUID attempt1 = checkoutForm(session).attempt();
        when(client.start(eq(91771L), eq(attempt1), anyString(), eq(bank1.toString()), eq(amount), any()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:abandoned-1", URI.create("https://bank.example/c1")));
        mvc.perform(post("/admin/billing/pay/pix").session(session)
                        .param("plan", "PREMIUM").param("token", checkoutForm(session).csrf().toString())
                        .param("bank", bank1.toString()).param("cpf", "12345678901").param("amount", "19.99"))
                .andExpect(redirectedUrl("https://bank.example/c1"));

        // Backdate first_debit to yesterday AND pendingStartedAt to 45 minutes ago -> expirePendingCheckout closes it!
        LocalDate yesterday = LocalDate.now(EfiScheduledPixGateway.ZONE).minusDays(1);
        db.update("update efi_pix_recurrences set first_debit=? where request_id=?", java.sql.Date.valueOf(yesterday), attempt1.toString());
        var sub = subscriptions.findByStoreId(91771L).orElseThrow();
        sub.setPendingStartedAt(Instant.now().minus(45, ChronoUnit.MINUTES));
        subscriptions.saveAndFlush(sub);

        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        mvc.perform(get("/admin/billing/status").session(session)).andExpect(jsonPath("$.state").value("pending"));
        verify(client, never()).cancel("urn:efi:abandoned-1");
        assertThat(subscriptions.findByStoreId(91771L).orElseThrow().getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        when(client.cancel("urn:efi:abandoned-1")).thenReturn(cancelled("urn:efi:abandoned-1"));
        assertThat(billing.expirePendingCheckout(91771L)).isTrue();
        assertThat(subscriptions.findByStoreId(91771L).orElseThrow().getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(db.queryForObject("select status from efi_pix_recurrences where request_id=?", String.class, attempt1.toString()))
                .isEqualTo("expirada");

        // Now start a new attempt 2 and switch bank/CPF while still PENDING -> old attempt canceled, fresh UUID & future first_debit used!
        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        UUID attempt2 = checkoutForm(session).attempt();
        assertThat(attempt2).isNotEqualTo(attempt1);
        when(client.start(eq(91771L), eq(attempt2), anyString(), eq(bank1.toString()), eq(amount), any()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:abandoned-2", URI.create("https://bank.example/c2")));
        mvc.perform(post("/admin/billing/pay/pix").session(session)
                        .param("plan", "PREMIUM").param("token", checkoutForm(session).csrf().toString())
                        .param("bank", bank1.toString()).param("cpf", "12345678901").param("amount", "19.99"))
                .andExpect(redirectedUrl("https://bank.example/c2"));

        // Reopen form and submit with DIFFERENT bank & CPF -> must succeed with brand-new requestId and future first_debit!
        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        when(client.cancel("urn:efi:abandoned-2")).thenReturn(cancelled("urn:efi:abandoned-2"));
        var freshIdCaptor = org.mockito.ArgumentCaptor.forClass(UUID.class);
        var freshDateCaptor = org.mockito.ArgumentCaptor.forClass(LocalDate.class);
        when(client.start(eq(91771L), freshIdCaptor.capture(), eq("98765432100"), eq(bank2.toString()), eq(amount), freshDateCaptor.capture()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:fresh-3", URI.create("https://bank.example/c3")));
        mvc.perform(post("/admin/billing/pay/pix").session(session)
                        .param("plan", "PREMIUM").param("token", checkoutForm(session).csrf().toString())
                        .param("bank", bank2.toString()).param("cpf", "98765432100").param("amount", "19.99"))
                .andExpect(redirectedUrl("https://bank.example/c3"));
        assertThat(freshIdCaptor.getValue()).isNotEqualTo(attempt2);
        assertThat(freshDateCaptor.getValue()).isAfter(LocalDate.now(EfiScheduledPixGateway.ZONE));

        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        String checkoutCsrf = checkoutForm(session).csrf().toString();
        mvc.perform(get("/admin/billing/pay/pix/cancel").session(session))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/admin/billing/pay/pix/cancel").session(session).param("token", UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/billing/pay/pix/cancel").session(session).param("token", checkoutCsrf))
                .andExpect(status().isForbidden());
        verify(client, never()).cancel("urn:efi:fresh-3");

        var thirdAttempt = freshIdCaptor.getValue().toString();
        var providerList = json.createArrayNode();
        providerList.addObject().put("idProprio", thirdAttempt)
                .put("identificadorPagamento", "urn:efi:fresh-3").put("valor", "19.99").put("status", "pendente");
        when(client.list(any(), any())).thenReturn(providerList);
        when(client.cancel("urn:efi:fresh-3")).thenThrow(new PaymentGatewayException("Falha de revogação"));
        var cancelToken = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getModelAndView().getModel().get("pixCancelToken");
        mvc.perform(post("/admin/billing/pay/pix/cancel").session(session).param("token", cancelToken.toString()))
                .andExpect(flash().attributeExists("error"));
        var pending = subscriptions.findByStoreId(91771L).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(pending.getExternalReference()).isEqualTo(thirdAttempt);
        assertThat(db.queryForObject("select status from efi_pix_recurrences where request_id=?", String.class, thirdAttempt))
                .isEqualTo("pendente");

        doThrow(new EfiRecurringPixClient.PaymentNotFound()).when(client).cancel("urn:efi:fresh-3");
        var retryToken = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getModelAndView().getModel().get("pixCancelToken");
        mvc.perform(post("/admin/billing/pay/pix/cancel").session(session).param("token", retryToken.toString()))
                .andExpect(flash().attributeExists("message"));
        assertThat(subscriptions.findByStoreId(91771L).orElseThrow().getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
    }

    @Test
    void doesNotCancelAlreadyAuthorizedPixDuringExpiryAndAllowsCardFallbackWhenPendingAbandoned() throws Exception {
        var amount = new BigDecimal("19.99");
        var session = merchant(91771);
        when(card.provider()).thenReturn(PaymentProviderType.EFI);
        when(card.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        when(card.supports(any())).thenReturn(true);
        when(card.configured()).thenReturn(true);
        when(card.planAvailable(any(), any())).thenReturn(true);
        when(card.amount(any(PlanType.class))).thenReturn(amount);
        when(router.forStore(any())).thenReturn(Optional.of(card));
        when(router.requireForStore(any())).thenReturn(card);
        when(router.configured(PaymentProviderType.EFI_PIX)).thenReturn(true);
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(pix);

        var json = new ObjectMapper();
        UUID bank = UUID.randomUUID();
        var banks = json.createObjectNode();
        banks.putArray("participantes").addObject().put("identificador", bank.toString()).put("nome", "Banco A");
        when(client.participants()).thenReturn(banks);

        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        UUID attempt = checkoutForm(session).attempt();
        when(client.start(eq(91771L), eq(attempt), anyString(), eq(bank.toString()), eq(amount), any()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:auth-race", URI.create("https://bank.example/auth")));
        mvc.perform(post("/admin/billing/pay/pix").session(session)
                        .param("plan", "PREMIUM").param("token", checkoutForm(session).csrf().toString())
                        .param("bank", bank.toString()).param("cpf", "12345678901").param("amount", "19.99"))
                .andExpect(redirectedUrl("https://bank.example/auth"));

        // Make pendingStartedAt old, BUT remote API reports consent is already "ativa" (authorized): MUST NOT cancel!
        var sub = subscriptions.findByStoreId(91771L).orElseThrow();
        sub.setPendingStartedAt(Instant.now().minus(45, ChronoUnit.MINUTES));
        subscriptions.saveAndFlush(sub);
        var list = json.createArrayNode();
        list.addObject().put("idProprio", attempt.toString()).put("identificadorPagamento", "urn:efi:auth-race")
                .put("valor", "19.99").put("status", "ativa");
        when(client.list(any(), any())).thenReturn(list);

        assertThat(billing.expirePendingCheckout(91771L)).isFalse();
        verify(client, never()).cancel("urn:efi:auth-race");
        assertThat(subscriptions.findByStoreId(91771L).orElseThrow().getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(stores.findByStoreId(91771L).orElseThrow().getEffectivePlan()).isEqualTo(PlanType.PREMIUM);

        // Now reset to an unapproved abandoned attempt -> card payment (payWithEfi) clears abandoned EFI_PIX and succeeds!
        db.update("delete from efi_pix_recurrences where store_id=91771");
        subscriptions.deleteById(subscriptions.findByStoreId(91771L).orElseThrow().getId());
        subscriptions.flush();
        var store = stores.findByStoreId(91771L).orElseThrow();
        store.setPixProvisionalAccess(null, null);
        stores.saveAndFlush(store);

        when(client.list(any(), any())).thenReturn(json.createArrayNode());
        mvc.perform(get("/admin/billing/pay/pix").param("plan", "PREMIUM").session(session)).andExpect(status().isOk());
        UUID abandonedAttempt = checkoutForm(session).attempt();
        when(client.start(eq(91771L), eq(abandonedAttempt), anyString(), eq(bank.toString()), eq(amount), any()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:card-fallback", URI.create("https://bank.example/fb")));
        mvc.perform(post("/admin/billing/pay/pix").session(session)
                        .param("plan", "PREMIUM").param("token", checkoutForm(session).csrf().toString())
                        .param("bank", bank.toString()).param("cpf", "12345678901").param("amount", "19.99"))
                .andExpect(redirectedUrl("https://bank.example/fb"));

        when(card.planId(PlanType.PREMIUM)).thenReturn("plan-prem-1");
        var refHolder = new java.util.concurrent.atomic.AtomicReference<String>();
        when(card.createSubscription(eq(PlanType.PREMIUM), anyString(), anyString())).thenAnswer(inv -> {
            refHolder.set(inv.getArgument(1));
            return "efi-card-1";
        });
        var paidNode = json.createObjectNode().put("charge_id", "chg-1").put("status", "paid");
        when(card.pay(eq("efi-card-1"), any(), anyString(), nullable(String.class))).thenReturn(paidNode);
        when(card.getSubscription("efi-card-1")).thenAnswer(inv -> new GatewaySubscription(
                "efi-card-1", null, refHolder.get(), "active", "BRL", amount, Instant.now().plus(30, ChronoUnit.DAYS)));
        when(card.getLatestInvoice("efi-card-1")).thenReturn(Optional.of(new GatewayInvoice("chg-1", "efi-card-1", "chg-1", "paid")));
        when(router.require(PaymentProviderType.EFI)).thenReturn(card);
        var payer = new EfiGateway.EfiPayer("Maria Teste", "12345678901", "pix@example.invalid", "11999998888", "1990-01-01");
        when(client.cancel("urn:efi:card-fallback")).thenReturn(cancelled("urn:efi:card-fallback"));
        billing.payWithEfi(91771L, PlanType.PREMIUM, payer, "1234567890123456789012345", null, amount, amount);

        var activeCard = subscriptions.findByStoreId(91771L).orElseThrow();
        assertThat(activeCard.getProvider()).isEqualTo(PaymentProviderType.EFI);
        assertThat(activeCard.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(db.queryForObject("select status from efi_pix_recurrences where request_id=?", String.class, abandonedAttempt.toString()))
                .isEqualTo("cancelada");
    }

    @Test
    void scheduledPixMenuVisibilityRequiresGatewayConfigured() {
        var features = new br.com.nuvemcustomfields.properties.FeatureAccessProperties("91771:scheduled-pix");
        var unconfiguredGw = mock(EfiScheduledPixGateway.class);
        when(unconfiguredGw.configured()).thenReturn(false);
        var advice = new FeatureAppsMenuModelAdvice(features, unconfiguredGw, stores, null, new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags());
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setSession(merchant(91771));
        assertThat(advice.scheduledPixVisible(req)).isFalse();

        when(unconfiguredGw.configured()).thenReturn(true);
        assertThat(advice.scheduledPixVisible(req)).isTrue();
    }

    private static ObjectNode cancelled(String paymentId) {
        return new ObjectMapper().createObjectNode().put("identificadorPagamento", paymentId).put("status", "cancelado");
    }

    private MockHttpSession merchant(long id) {
        var store=new Store(); store.setStoreId(id); store.setAccessToken("test"); store.setStoreCountryCode("BR"); store.setStoreCurrency("BRL");
        store.setStoreEmail("pix@example.invalid"); stores.saveAndFlush(store);
        var session=new MockHttpSession(); session.setAttribute("storeId",id); return session;
    }
    private static EfiPixCheckoutController.CheckoutForm checkoutForm(MockHttpSession session) {
        return (EfiPixCheckoutController.CheckoutForm) session.getAttribute(EfiPixCheckoutController.CHECKOUT_FORM);
    }

}
