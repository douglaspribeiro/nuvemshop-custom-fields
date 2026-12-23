package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.repository.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BackofficeFormerSubscriberTest {
    @Autowired MockMvc mvc;
    @Autowired StoreRepository stores;
    @Autowired PaymentSubscriptionRepository subscriptions;
    @Autowired PlanEventRepository events;

    private PaymentSubscription add(long id, PaymentSubscriptionStatus status, int days) {
        var store = new Store();
        store.setStoreId(id);
        store.setStoreName("Loja-" + id);
        store.setStoreCountryCode("BR");
        stores.save(store);
        var sub = new PaymentSubscription();
        sub.setStoreId(id);
        sub.setProvider(PaymentProviderType.STRIPE);
        sub.setProviderSubscriptionId("contract-" + id);
        sub.setExternalReference("ref-" + id);
        sub.setPlan(PlanType.PREMIUM);
        sub.setCurrency("BRL");
        sub.setCountryCode("BR");
        sub.setAmountValue(BigDecimal.TEN);
        sub.setLastPaymentId("charge-" + id);
        sub.setLastPaymentStatus("failed");
        sub.setStatus(status);
        if (days >= 0) {
            sub.markPaidStartedAt(Instant.parse("2025-01-10T12:00:00Z"));
            sub.startRenewalFailure(Instant.now().minus(days, ChronoUnit.DAYS), sub.getLastPaymentId());
        }
        return subscriptions.save(sub);
    }

    @Test void showsPaidHistoryAndOnlyOffersConfirmedSuspensionsInPriorityOrder() throws Exception {
        String path = "/backoffice/former-subscribers";
        mvc.perform(get(path)).andExpect(redirectedUrl("/backoffice/login"));
        add(71001, PaymentSubscriptionStatus.ERROR, 10);
        add(71002, PaymentSubscriptionStatus.PAST_DUE, 2);
        add(71003, PaymentSubscriptionStatus.PAST_DUE, 5);
        add(71004, PaymentSubscriptionStatus.PAST_DUE, 0);
        add(71005, PaymentSubscriptionStatus.CANCELED, 3);
        add(71006, PaymentSubscriptionStatus.ERROR, -1);
        add(71007, PaymentSubscriptionStatus.ERROR, 2).setProviderEnvironment(PaymentEnvironment.SANDBOX);
        add(71008, PaymentSubscriptionStatus.ERROR, 2).setLastPaymentStatus("paid");
        add(71009, PaymentSubscriptionStatus.ACTIVE, 2);
        add(71010, PaymentSubscriptionStatus.CANCELED, 3).setCancellationRequestedAt(Instant.now());
        add(71011, PaymentSubscriptionStatus.PENDING, -1).setLastPaymentStatus("waiting");
        add(71012, PaymentSubscriptionStatus.PENDING, -1).setLastError("gateway indisponível");
        add(71013, PaymentSubscriptionStatus.PAST_DUE, 3).setCancellationPending(true);
        var admin = add(71014, PaymentSubscriptionStatus.CANCELED, 3);
        admin.setCancellationRequestedAt(Instant.now());
        admin.setCancellationByBackoffice(true);
        admin.setCurrentPeriodEnd(Instant.parse("2025-02-10T12:00:00Z"));
        var end = new PlanEvent();
        end.setStoreId(71003L);
        end.setSource("PAYMENT_RECONCILE");
        end.setFromPlan(PlanType.PREMIUM);
        end.setToPlan(PlanType.FREE);
        events.saveAndFlush(end);
        var session = new MockHttpSession();
        session.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        var html = mvc.perform(get(path).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).containsSubsequence("Loja-71003", "10/01/2025", end.getCreatedAt().toString().substring(0, 10),
                        "Loja-71002", "Loja-71001")
                .contains("Em tolerância", "Cancelamento", "Verificar cobrança", "estão pausadas")
                .contains("Loja-71006", "Loja-71012", "Loja-71014", "10/02/2025", "Expirada", "Erro no gateway",
                        "/backoffice/stores/71003#store-email", "/backoffice/stores/71003/configuration")
                .doesNotContain("Loja-71007", "Loja-71009", "Loja-71010", "Loja-71011", "Loja-71013");
        assertThat(html.split("data-renewal-contact", -1)).hasSize(4);
    }
}
