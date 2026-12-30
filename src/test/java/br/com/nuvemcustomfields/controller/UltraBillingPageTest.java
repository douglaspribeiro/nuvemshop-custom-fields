package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.math.BigDecimal;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class UltraBillingPageTest {
    @Autowired MockMvc mvc;
    @Autowired StoreRepository stores;
    @MockitoBean PaymentSubscriptionService payments;
    @MockitoBean br.com.nuvemcustomfields.service.CurrencyEstimateService fx;
    @MockitoBean br.com.nuvemcustomfields.service.EfiUpgradeService upgrades;
    private MockHttpSession session;
    private PaymentSubscription subscription;

    @BeforeEach void setup() {
        stores.findByStoreId(991120L).ifPresent(stores::delete);
        stores.flush();
        Store store = new Store();
        store.setStoreId(991120L); store.setAccessToken("test"); store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL"); store.setPlan(PlanType.PREMIUM_PLUS); store.setStoreName("Ultra test");
        stores.save(store);
        session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, store.getStoreId());
        subscription = new PaymentSubscription();
        subscription.setStoreId(store.getStoreId()); subscription.setProvider(PaymentProviderType.EFI);
        subscription.setPlan(PlanType.PREMIUM_PLUS); subscription.setStatus(PaymentSubscriptionStatus.ACTIVE);
        subscription.setAccessActive(true); subscription.setCurrency("BRL");
        subscription.setAmountValue(new BigDecimal("29.99"));
        when(payments.find(store.getStoreId())).thenReturn(Optional.of(subscription));
        when(payments.available(any())).thenReturn(true);
        when(payments.anyGatewayEnabled()).thenReturn(true);
        when(payments.currency(any())).thenReturn("BRL");
        when(payments.amount(any(), eq(PlanType.PREMIUM))).thenReturn(new BigDecimal("19.99"));
        when(payments.amount(any(), eq(PlanType.PREMIUM_PLUS))).thenReturn(new BigDecimal("29.99"));
        when(payments.amount(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(new BigDecimal("59.90"));
        when(payments.upgradeAmount(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(new BigDecimal("59.90"));
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(true);
    }

    @Test void existingSubscriberSeesTheirPlanWithoutANewSubscriptionPitch() throws Exception {
        String body=mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("Você já tem o plano Pro", "Ver minha assinatura", "id=\"billing-subscription\"");
        assertThat(body).doesNotContain("billing-free-option");
        subscription.setAccessActive(false);subscription.setStatus(PaymentSubscriptionStatus.CANCELED);
        String inactive=mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(inactive).doesNotContain("Você já tem o plano Pro");
        assertThat(inactive).contains("billing-free-option");
    }

    @Test void dodoTestOnlyShowsThePlanWithTheBoundProduct() throws Exception {
        subscription.setAccessActive(false); subscription.setStatus(PaymentSubscriptionStatus.CANCELED);
        when(payments.provider(any())).thenReturn(Optional.of(PaymentProviderType.DODO_TEST));
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM))).thenReturn(true);
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_PLUS))).thenReturn(false);
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(false);
        String page = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(page).contains("billing-plan-essential", "test-plan-selection")
                .doesNotContain("billing-plan-pro", "billing-plan-ultra", "value=\"PREMIUM_PLUS\"", "value=\"PREMIUM_ULTRA\"");
    }

    @Test void manualPlanOverrideTakesPrecedenceOverTheGatewayStatus() throws Exception {
        Store store = stores.findByStoreId(subscription.getStoreId()).orElseThrow();
        store.setManualPlanOverride(true);
        stores.saveAndFlush(store);

        String withSubscription = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(withSubscription).contains("<strong>Manual</strong>").doesNotContain("<strong>Ativa</strong>");

        when(payments.find(store.getStoreId())).thenReturn(Optional.empty());
        String withoutSubscription = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(withoutSubscription).contains("<strong>Manual</strong>");
    }

    @Test void activeLegacyDodoSubscriptionStillShowsPlansFromTheCurrentRoute() throws Exception {
        subscription.setProvider(PaymentProviderType.DODO_TEST);
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM))).thenReturn(true);
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_PLUS))).thenReturn(true);
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(true);

        String page = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("billing-plan-essential", "billing-plan-pro", "billing-plan-ultra");
    }

    @Test void argentineStoreSeesAnEstimateWithoutChangingTheDollarQuote() throws Exception {
        var store = stores.findByStoreId(991120L).orElseThrow(); store.setStoreCountryCode("AR"); store.setPlan(PlanType.FREE); stores.saveAndFlush(store);
        subscription.setAccessActive(false); subscription.setStatus(PaymentSubscriptionStatus.PENDING);
        when(payments.provider(any())).thenReturn(Optional.of(PaymentProviderType.DODO_TEST));
        when(payments.currency(any())).thenReturn("USD");
        when(payments.amount(any(), eq(PlanType.PREMIUM))).thenReturn(new BigDecimal("4.99"));
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM))).thenReturn(true);
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(false);
        when(fx.estimate("AR", "USD", new BigDecimal("4.99"))).thenReturn(Optional.of(
                new br.com.nuvemcustomfields.service.CurrencyEstimateService.Estimate("ARS",new BigDecimal("7485"),java.time.LocalDate.of(2026,10,15))));
        String page = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("USD 4.99", "ARS 7.485", "Cobro en USD", "Rates By Exchange Rate API");
    }

    @Autowired br.com.nuvemcustomfields.service.PlanCatalogService planCatalog;

    @Test void pendingCheckoutIsHandledAutomaticallyWithoutAdditionalChoices() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        subscription.setStatus(PaymentSubscriptionStatus.PENDING); subscription.setAccessActive(false);
        subscription.setCheckoutUrl("https://checkout.creem.io/ch_1");
        String plans = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(plans).contains("/admin/billing/checkout").doesNotContain("/admin/billing/resume", "Continuar contratação");
        verify(payments).expirePendingCheckout(subscription.getStoreId());
    }

    @Test void overdueArgentineMerchantUpdatesTheExistingSubscriptionFromEitherForm() throws Exception {
        var store = stores.findByStoreId(subscription.getStoreId()).orElseThrow();
        store.setStoreCountryCode("AR");
        store.setPlan(PlanType.FREE);
        stores.saveAndFlush(store);
        subscription.setProvider(PaymentProviderType.CREEM);
        subscription.setProviderSubscriptionId("sub_1");
        subscription.setStatus(PaymentSubscriptionStatus.PAST_DUE);
        subscription.setAccessActive(false);
        String portal = "https://www.creem.io/my-orders/login/test";
        when(payments.paymentMethodPortal(store.getStoreId())).thenReturn(portal);

        String page = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Actualizar medio de pago", "/admin/billing/payment-method")
                .doesNotContain("/admin/billing/checkout");
        mvc.perform(post("/admin/billing/payment-method").session(session)).andExpect(redirectedUrl(portal));
        mvc.perform(post("/admin/billing/checkout").session(session).param("plan", "PREMIUM"))
                .andExpect(redirectedUrl(portal));
        verify(payments, never()).startCheckout(anyLong(), any());
        when(payments.paymentMethodPortal(store.getStoreId())).thenThrow(new IllegalStateException("Erro interno"));
        mvc.perform(post("/admin/billing/checkout").session(session).param("plan", "PREMIUM"))
                .andExpect(redirectedUrl("/admin/billing"))
                .andExpect(flash().attribute("error", "No pudimos abrir el portal de pagos. Actualizá la página y volvé a intentarlo."));
    }

    @Test void clickingSubscribeStartsCheckoutDirectly() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        subscription.setStatus(PaymentSubscriptionStatus.CANCELED); subscription.setAccessActive(true);
        when(payments.startCheckout(subscription.getStoreId(), PlanType.PREMIUM))
                .thenReturn("https://checkout.creem.io/new_checkout");
        mvc.perform(post("/admin/billing/checkout").session(session).param("plan", "PREMIUM"))
                .andExpect(redirectedUrl("https://checkout.creem.io/new_checkout"));
    }

    @Test void acceptedCreemUpgradeShowsConfirmationInProgressWithoutError() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        when(payments.upgrade(subscription.getStoreId(), PlanType.PREMIUM_ULTRA, new BigDecimal("59.90")))
                .thenReturn(false);
        mvc.perform(post("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA").param("amount", "59.90"))
                .andExpect(redirectedUrl("/admin/billing"))
                .andExpect(flash().attribute("message", org.hamcrest.Matchers.containsString("confirmando")))
                .andExpect(flash().attributeCount(1));
    }

    @Test void confirmedCreemUpgradeShowsSuccess() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        when(payments.upgrade(subscription.getStoreId(), PlanType.PREMIUM_ULTRA, new BigDecimal("59.90")))
                .thenReturn(true);
        mvc.perform(post("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA").param("amount", "59.90"))
                .andExpect(flash().attribute("message", org.hamcrest.Matchers.containsString("Upgrade confirmado")))
                .andExpect(flash().attributeCount(1));
    }

    @Test void timeoutAfterPersistingTargetShowsPendingWithoutEncouragingAnotherCharge() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        when(payments.upgrade(subscription.getStoreId(), PlanType.PREMIUM_ULTRA, new BigDecimal("59.90")))
                .thenAnswer(i -> {
                    subscription.requestUpgrade(PlanType.PREMIUM_ULTRA, new BigDecimal("59.90"), "prod_ultra");
                    throw new br.com.nuvemcustomfields.payment.PaymentGatewayException("timeout");
                });
        mvc.perform(post("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA").param("amount", "59.90"))
                .andExpect(flash().attribute("message", org.hamcrest.Matchers.containsString("confirmando")))
                .andExpect(flash().attributeCount(1));
        verify(payments).upgrade(subscription.getStoreId(), PlanType.PREMIUM_ULTRA, new BigDecimal("59.90"));
    }

    @Test void webhookAlreadyConfirmedUpgradeOverridesStaleFailure() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        when(payments.upgrade(subscription.getStoreId(), PlanType.PREMIUM_ULTRA, new BigDecimal("59.90")))
                .thenAnswer(i -> {
                    subscription.setPlan(PlanType.PREMIUM_ULTRA); subscription.clearUpgrade();
                    throw new br.com.nuvemcustomfields.payment.PaymentGatewayException("timeout");
                });
        mvc.perform(post("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA").param("amount", "59.90"))
                .andExpect(flash().attribute("message", org.hamcrest.Matchers.containsString("Upgrade confirmado")))
                .andExpect(flash().attributeCount(1));
    }

    @Test void priceValidationFailureStillShowsError() throws Exception {
        subscription.setProvider(PaymentProviderType.CREEM);
        when(payments.upgrade(subscription.getStoreId(), PlanType.PREMIUM_ULTRA, new BigDecimal("59.90")))
                .thenThrow(new IllegalArgumentException("O preço mudou."));
        mvc.perform(post("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA").param("amount", "59.90"))
                .andExpect(flash().attribute("error", "O preço mudou."))
                .andExpect(flash().attributeCount(1));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void billingComparisonShowsConfiguredLimits() throws Exception {
        planCatalog.createVersion(PlanType.PREMIUM_PLUS, "Pro", "", "PREMIUM_PLUS", "BRL",
                new BigDecimal("29.99"), 75, 6, planCatalog.today(), null);
        String plans = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(plans).contains("75 produtos personalizados", "6 campos por produto",
                        "2 GB de armazenamento", "10 GB de armazenamento", "até 20 MB por arquivo", "90 dias após o pedido")
                .doesNotContain("20 GB de armazenamento", "50 produtos personalizados", "Templates por nicho", "??billing.");
        assertThat(plans.split("billing-shared-features",-1)).hasSize(2);
        if (Boolean.getBoolean("ncf.billing.export")) {
            String html=plans.replaceAll("(?s)<script\\b[^>]*>.*?</script>", "");
            for (String stylesheet : java.util.List.of("app.css","merchant.css","billing.css")) {
                String css=new String(getClass().getResourceAsStream("/static/styles/"+stylesheet).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                html=html.replaceAll("<link[^>]+href=\"/styles/"+stylesheet.replace(".","\\.")+"[^\"]*\"[^>]*>", java.util.regex.Matcher.quoteReplacement("<style>"+css+"</style>"));
            }
            java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/ncf-plan-review.html"),html);
        }
    }

    @Test void activeProCanReachUltraConfirmationAndSubmitReviewedPrice() throws Exception {
        String plans = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(plans).contains("Atendimento prioritário", "/admin/billing/upgrade?plan=PREMIUM_ULTRA");
        mvc.perform(get("/admin/billing/upgrade").param("plan", "PREMIUM_ULTRA").session(session))
                .andExpect(redirectedUrl("/admin/billing/upgrade/efi?plan=PREMIUM_ULTRA"));
        mvc.perform(post("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA").param("amount", "59.90"))
                .andExpect(redirectedUrl("/admin/billing/upgrade/efi?plan=PREMIUM_ULTRA"));
        verify(payments, never()).upgrade(anyLong(),any(),any());
    }

    @Test void disabledUltraCatalogHidesPurchaseWhileOtherPlansStillRender() throws Exception {
        when(payments.planAvailable(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(false);
        String plans = mvc.perform(get("/admin/billing").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(plans).contains("50 produtos personalizados", "Ultra").doesNotContain("/admin/billing/upgrade?plan=PREMIUM_ULTRA");
        mvc.perform(get("/admin/billing/upgrade").session(session).param("plan", "PREMIUM_ULTRA"))
                .andExpect(redirectedUrl("/admin/billing"));
    }

    @Test void paymentAndUpgradePagesRenderAnalyticsWithAmountsAndAnonymousContext() throws Exception {
        when(payments.provider(any())).thenReturn(Optional.of(PaymentProviderType.EFI));
        when(payments.efiQuote(any(), any())).thenReturn(new br.com.nuvemcustomfields.service.WinbackDiscountService.Quote(
                "VOLTA", new BigDecimal("59.90"), new BigDecimal("29.95")));
        String payment = mvc.perform(get("/admin/billing/pay").param("plan", "PREMIUM_ULTRA").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(payment).contains("billing-analytics.js", "step: \"payment\"").doesNotContain("GA4_API_SECRET");
        var a = new UpgradeAdjustment();
        a.setStoreId(991120L); a.setSourcePlan(PlanType.PREMIUM_PLUS); a.setTargetPlan(PlanType.PREMIUM_ULTRA);
        a.setSourceAmount(new BigDecimal("29.99")); a.setRegularAmount(new BigDecimal("59.90"));
        a.setDueAmount(new BigDecimal("8.97")); a.setTargetProrated(new BigDecimal("20.00"));
        a.setDiscountAmount(BigDecimal.ZERO); a.setCreditAmount(new BigDecimal("11.03"));
        a.setPeriodEnd(java.time.Instant.now().plusSeconds(86400)); a.setEnvironment(PaymentEnvironment.SANDBOX);
        when(upgrades.quote(eq(991120L),eq(PlanType.PREMIUM_ULTRA),isNull())).thenReturn(a);
        when(upgrades.owned(991120L,a.getId())).thenReturn(a);
        String review = mvc.perform(get("/admin/billing/upgrade/efi").param("plan", "PREMIUM_ULTRA").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(review).contains("billing-analytics.js", "upgrade_review", "8.97", "59.90", "sandbox: true");
        String upgradePayment = mvc.perform(get("/admin/billing/upgrade/efi/pay").param("id",a.getId()).session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(upgradePayment).contains("billing-analytics.js", "8.97", "flow: \"upgrade\"");
    }

    @Test void reactivationOpensThePreviousPlanWithoutAPlanSelectionAndBindsTheStore() throws Exception {
        when(payments.reactivationPlan(991120L)).thenReturn(Optional.of(PlanType.PREMIUM_ULTRA));
        when(payments.provider(any())).thenReturn(Optional.of(PaymentProviderType.EFI));
        when(payments.efiQuote(any(), eq(PlanType.PREMIUM_ULTRA))).thenReturn(new br.com.nuvemcustomfields.service.WinbackDiscountService.Quote(
            null, new BigDecimal("59.90"), new BigDecimal("59.90")));
        String page = mvc.perform(get("/admin/billing/reactivate").session(session).param("storeId", "991120")
            .param("plan", "PREMIUM")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Reativar meu plano Ultra", "Atualizar cartão e reativar", "value=\"PREMIUM_ULTRA\"", "action=\"/admin/billing/reactivate\"")
            .doesNotContain("<select name=\"plan\"");
        mvc.perform(get("/admin/billing/reactivate").session(session).param("storeId", "999999"))
            .andExpect(redirectedUrl("/admin/billing"));
        verify(payments, never()).reactivateWithEfi(anyLong(), any(), any(), any(), any());
    }

    @Test void otherProviderUpgradeConfirmationRendersAnalytics() throws Exception {
        subscription.setProvider(PaymentProviderType.MERCADO_PAGO);
        String page = mvc.perform(get("/admin/billing/upgrade").param("plan","PREMIUM_ULTRA").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("billing-analytics.js", "upgrade_review", "MERCADO_PAGO");
    }
}
