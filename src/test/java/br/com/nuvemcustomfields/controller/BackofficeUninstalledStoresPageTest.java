package br.com.nuvemcustomfields.controller;

import static br.com.nuvemcustomfields.BackofficeTestSession.backofficeAdmin;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.StoreOrderSales;
import br.com.nuvemcustomfields.entity.StoreOrderSalesId;
import br.com.nuvemcustomfields.entity.StoreSalesSync;
import br.com.nuvemcustomfields.repository.StoreOrderSalesRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.StoreSalesSyncRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import br.com.nuvemcustomfields.service.StoreDataErasureService;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class BackofficeUninstalledStoresPageTest {

    private static final long ACTIVE_ID = 998877661L;
    private static final long UNINSTALLED_ID = 998877662L;
    private static final long PENDING_ID = 998877663L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StoreRepository stores;

    @Autowired
    private StoreOrderSalesRepository orderSales;

    @Autowired
    private StoreSalesSyncRepository syncStates;

    @Autowired
    private StoreDataErasureService erasure;

    @Autowired
    private br.com.nuvemcustomfields.service.StoreDepartureService departures;

    private MockHttpSession session;

    @Autowired
    private br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository subscriptions;

    @BeforeEach
    void setUp() {
        cleanUp();
        Store active = new Store();
        active.setStoreId(ACTIVE_ID);
        active.setStoreName("Teste Menu Ativa");
        active.setStoreCurrency("BRL");
        stores.save(active);

        Store uninstalled = new Store();
        uninstalled.setStoreId(UNINSTALLED_ID);
        uninstalled.setStoreName("Teste Menu Desinstalada");
        uninstalled.setUninstalledAt(Instant.parse("2026-09-28T12:00:00Z"));
        stores.save(uninstalled);

        session = new MockHttpSession();
        backofficeAdmin(session);
    }

    @AfterEach
    void cleanUp() {
        orderSales.deleteById(new StoreOrderSalesId(ACTIVE_ID, 101L));
        orderSales.deleteById(new StoreOrderSalesId(ACTIVE_ID, 103L));
        orderSales.deleteById(new StoreOrderSalesId(UNINSTALLED_ID, 102L));
        syncStates.deleteById(ACTIVE_ID);
        syncStates.deleteById(UNINSTALLED_ID);
        syncStates.deleteById(PENDING_ID);
        stores.findByStoreId(PENDING_ID).ifPresent(stores::delete);
        stores.findByStoreId(ACTIVE_ID).ifPresent(stores::delete);
        stores.findByStoreId(UNINSTALLED_ID).ifPresent(stores::delete);
    }

    @Test
    void menuShowsOnlyUninstalledStoresAndKeepsFilterWhenSearching() throws Exception {
        mockMvc.perform(get("/backoffice/stores")
                        .param("status", "uninstalled")
                        .param("q", "Teste Menu")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Teste Menu Desinstalada")))
                .andExpect(content().string(not(containsString("Teste Menu Ativa"))))
                .andExpect(content().string(containsString("name=\"status\" value=\"uninstalled\"")))
                .andExpect(content().string(containsString("28/09/2026")));
    }

    @Test
    void menuRequiresBackofficeSession() throws Exception {
        mockMvc.perform(get("/backoffice/stores").param("status", "uninstalled"))
                .andExpect(redirectedUrl("/backoffice/login"));
    }

    @Test
    @Transactional
    void bothStoreListsShowManualForAPlanOverrideWithoutASubscription() throws Exception {
        Store store = stores.findByStoreId(ACTIVE_ID).orElseThrow();
        store.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);
        stores.saveAndFlush(store);

        for (String path : List.of("/backoffice", "/backoffice/stores")) {
            mockMvc.perform(get(path).session(session).param("q", "Teste Menu Ativa"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("<span>Manual</span>")))
                    .andExpect(content().string(not(containsString("class=\"status-muted\">Sem assinatura"))));
        }
    }

    @Test
    @Transactional
    void overviewCombinesPlanPaymentCountryAndSearchFilters() throws Exception {
        Store store = stores.findByStoreId(ACTIVE_ID).orElseThrow();
        store.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS);
        store.setStoreCountryCode("BR");
        stores.save(store);
        var sub = new br.com.nuvemcustomfields.entity.PaymentSubscription();
        sub.setStoreId(ACTIVE_ID);
        sub.setProvider(br.com.nuvemcustomfields.entity.PaymentProviderType.EFI);
        sub.setExternalReference("overview-filter-" + ACTIVE_ID);
        sub.setPlan(br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS);
        sub.setCurrency("BRL");
        sub.setAmountValue(BigDecimal.TEN);
        sub.setStatus(br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus.PAST_DUE);
        subscriptions.saveAndFlush(sub);
        mockMvc.perform(get("/backoffice").session(session).param("q", "Teste Menu")
                        .param("plan", "PREMIUM_PLUS").param("status", "PAST_DUE").param("country", "BR"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Teste Menu Ativa")))
                .andExpect(content().string(not(containsString("Teste Menu Desinstalada"))));
        mockMvc.perform(get("/backoffice").session(session).param("q", "Teste Menu").param("status", "UNINSTALLED"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Teste Menu Desinstalada")))
                .andExpect(content().string(not(containsString("Teste Menu Ativa"))));
    }

    @Test
    @Transactional
    void erasurePendingStoresDoNotLeakIntoActiveSalesTotals() {
        long ordersBefore=orderSales.personalizedOrdersFromSyncedActiveStores();
        long itemsBefore=orderSales.personalizedItemsFromSyncedActiveStores();
        var state=new StoreSalesSync(ACTIVE_ID);state.setComplete(true);syncStates.saveAndFlush(state);
        orderSales.saveAndFlush(new StoreOrderSales(ACTIVE_ID,101L,3,2,Instant.now(),new BigDecimal("12.00"),"BRL"));
        var pending=stores.findByStoreId(ACTIVE_ID).orElseThrow();pending.setErasureRequestedAt(Instant.now());stores.saveAndFlush(pending);
        assertThat(orderSales.personalizedOrdersFromSyncedActiveStores()).isEqualTo(ordersBefore);
        assertThat(orderSales.personalizedItemsFromSyncedActiveStores()).isEqualTo(itemsBefore);
        assertThat(orderSales.findSales(org.springframework.data.domain.PageRequest.of(0,50)).getContent())
                .noneMatch(row->row.getId().getStoreId().equals(ACTIVE_ID));
    }

    @Test
    @Transactional
    void historicalTotalSurvivesErasureAndDoesNotExposeDeletedStore() throws Exception {
        long before = departures.summary().getTotal();
        erasure.erase(ACTIVE_ID);
        mockMvc.perform(get("/backoffice/stores").param("status", "uninstalled").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("saídas no histórico")))
                .andExpect(content().string(containsString("totais anônimos")))
                .andExpect(content().string(not(containsString("Teste Menu Ativa"))))
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(
                        ((br.com.nuvemcustomfields.service.StoreDepartureService.Summary)
                                result.getModelAndView().getModel().get("departures")).getTotal()).isEqualTo(before + 1));
    }

    @Test
    void backofficeDashboardShowsSalesSynchronizationCoverage() throws Exception {
        mockMvc.perform(get("/backoffice").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Vendas com personalização")))
                .andExpect(content().string(containsString("Itens personalizados vendidos")))
                .andExpect(content().string(containsString("Os totais exibidos são parciais")));
    }

    @Test
    void dashboardSumsOnlyCompletedActiveStores() throws Exception {
        Store pending = new Store();
        pending.setStoreId(PENDING_ID);
        pending.setStoreName("Teste histórico pendente");
        stores.save(pending);

        orderSales.save(new StoreOrderSales(ACTIVE_ID, 101L, 5, 3));
        orderSales.save(new StoreOrderSales(ACTIVE_ID, 103L, 6, 0));
        orderSales.save(new StoreOrderSales(UNINSTALLED_ID, 102L, 20, 10));
        StoreSalesSync active = new StoreSalesSync(ACTIVE_ID);
        active.setComplete(true);
        syncStates.save(active);
        StoreSalesSync uninstalled = new StoreSalesSync(UNINSTALLED_ID);
        uninstalled.setComplete(true);
        syncStates.save(uninstalled);

        mockMvc.perform(get("/backoffice").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Vendas com personalização</span><strong>1 (parcial)</strong>")))
                .andExpect(content().string(containsString("Itens personalizados vendidos</span><strong>3 (parcial)</strong>")));
    }

    @Test
    void salesPageShowsStoreAndProductValueOnlyForActiveSyncedOrders() throws Exception {
        orderSales.save(new StoreOrderSales(ACTIVE_ID, 101L, 3, 2,
                Instant.parse("2026-09-28T12:00:00Z"), new BigDecimal("37.50")));
        orderSales.save(new StoreOrderSales(ACTIVE_ID, 103L, 4, 0,
                Instant.parse("2026-09-29T12:00:00Z"), new BigDecimal("99.00")));
        orderSales.save(new StoreOrderSales(UNINSTALLED_ID, 102L, 4, 0,
                Instant.parse("2026-09-27T12:00:00Z"), new BigDecimal("99.00")));
        StoreSalesSync active = new StoreSalesSync(ACTIVE_ID);
        active.setComplete(true);
        active.setPersonalizedValueBackfilled(true);
        syncStates.save(active);
        StoreSalesSync uninstalled = new StoreSalesSync(UNINSTALLED_ID);
        uninstalled.setComplete(true);
        syncStates.save(uninstalled);

        mockMvc.perform(get("/backoffice").session(session))
                .andExpect(content().string(containsString("href=\"/backoffice/sales\"")));
        mockMvc.perform(get("/backoffice/sales").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Teste Menu Ativa")))
                .andExpect(content().string(containsString("BRL")))
                .andExpect(content().string(containsString("37,50")))
                .andExpect(content().string(not(containsString("#103"))))
                .andExpect(content().string(not(containsString("99,00"))))
                .andExpect(content().string(not(containsString("Teste Menu Desinstalada"))));
        mockMvc.perform(get("/backoffice/sales"))
                .andExpect(redirectedUrl("/backoffice/login"));
    }

    @Test
    void removesUnpersonalizedOrdersByCompositeId() {
        StoreOrderSalesId id = new StoreOrderSalesId(ACTIVE_ID, 103L);
        orderSales.save(new StoreOrderSales(ACTIVE_ID, 103L, 4, 0));

        orderSales.deleteAllByIdInBatch(List.of(id));

        assertThat(orderSales.existsById(id)).isFalse();
    }
}
