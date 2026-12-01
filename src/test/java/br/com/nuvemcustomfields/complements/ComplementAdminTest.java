package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.dto.ProductPage;
import br.com.nuvemcustomfields.dto.ProductSummary;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.SupportApp;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.SupportTicketRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.DiscordSupportWebhookClient;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.ResourceAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ComplementAdminTest {
    private static final String HOME = "/admin/apps/complements";
    private static final AtomicLong STORE_IDS = new AtomicLong(985000L);

    @Autowired MockMvc mvc;
    @Autowired DataSource source;
    @Autowired StoreRepository stores;
    @Autowired ComplementOffers offers;
    @Autowired SupportTicketRepository tickets;
    @MockitoBean DiscordSupportWebhookClient discord;
    @MockitoBean NuvemshopApiClient catalog;
    @MockitoBean ComplementInstallations installations;
    @MockitoBean FeatureAccessProperties features;
    MockHttpSession session;
    long storeId;
    String csrf;

    @BeforeEach void setup() throws Exception {
        var migration = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V91__product_complements.sql"),
                new ClassPathResource("db/migration/V94__complement_offer_appearance.sql"),
                new ClassPathResource("db/migration/V95__complement_offer_subtitle_and_accent.sql"));
        if (storeTableMissing()) migration.execute(source);
        session = merchant("read_products");
        when(features.allows(anyLong(), eq(FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS))).thenReturn(true);
        storeId = (Long) session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        when(features.allows(storeId, FeatureAccessProperties.Feature.APPS_MENU)).thenReturn(true);
        mvc.perform(get(HOME).session(session)).andExpect(status().isOk());
        csrf = (String) session.getAttribute("complementAdminCsrf");
        when(catalog.listProducts(any(), anyInt(), anyInt(), nullable(String.class)))
                .thenReturn(new ProductPage(List.of(new ProductSummary(10L,"Agenda"), new ProductSummary(20L,"Passante")),
                        1,30,2,false,null));
        when(catalog.getCatalogProduct(any(), eq(10L))).thenReturn(product(10, 11, "Agenda"));
        when(catalog.getCatalogProduct(any(), eq(20L))).thenReturn(product(20, 21, "Passante"));
    }

    @Test void publicPagesExplainInstallationAndUseTheOwnApplicationLink() throws Exception {
        mvc.perform(get("/complementos/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Como instalar")))
                .andExpect(content().string(containsString("instalação por esta página ainda não está disponível")));
        when(installations.authorizationUrl()).thenReturn(java.util.Optional.of("https://www.nuvemshop.com.br/apps/123/authorize"));
        mvc.perform(get("/complementos/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("https://www.nuvemshop.com.br/apps/123/authorize")))
                .andExpect(content().string(containsString("href=\"/complementos/privacidade/\"")));
        mvc.perform(get("/complementos/privacidade/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Política de Privacidade")))
                .andExpect(content().string(containsString("Direitos e contato")));
    }

    @Test void appSwitcherOnlyOpensComplementsForStoresWithAccess() throws Exception {
        optIntoPreview();
        when(features.allows(storeId, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).thenReturn(false);
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("href=\"/admin/apps\""))))
                .andExpect(content().string(not(containsString("apps-switcher-trigger"))));
        mvc.perform(get("/admin/apps").session(session)).andExpect(status().isForbidden());
        when(features.allows(storeId, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).thenReturn(true);
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/admin/apps/complements\"")));
        String html = mvc.perform(get(HOME).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).containsOnlyOnce("class=\"apps-sidebar\"")
                .contains("/support/?app=complements", "/admin/suggestions?app=complements", "/styles/complements.css?v=");
    }

    @Test void standaloneEntryUsesItsOwnSessionAndDoesNotExposeOtherApplications() throws Exception {
        var identity = stores.findByStoreId(storeId).orElseThrow();
        when(installations.install("code")).thenReturn(storeId);
        when(installations.store(storeId)).thenReturn(java.util.Optional.of(identity));

        String settings = HOME + "/settings";
        mvc.perform(get(settings).session(session)).andExpect(status().isNotFound());

        var callback = mvc.perform(get("/complements/oauth/callback").param("code", "code").session(session))
                .andExpect(redirectedUrl(HOME)).andReturn();
        var standalone = (MockHttpSession) callback.getRequest().getSession(false);
        assertThat(standalone.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();

        String html = mvc.perform(get(HOME).session(standalone)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("href=\"/admin/apps/complements/new\"")
                .doesNotContain("apps-switcher-trigger", "href=\"/admin/apps\"", "href=\"/admin/products\"");
        assertThat(html).contains("href=\"" + settings + "\"");
        mvc.perform(get(settings).session(standalone)).andExpect(status().isOk())
                .andExpect(model().attribute("canReadCatalog", true))
                .andExpect(model().attribute("canCreateProducts", false))
                .andExpect(content().string(not(containsString("apps-switcher-trigger"))));
        mvc.perform(get("/admin/apps").session(standalone)).andExpect(redirectedUrl(HOME));
        mvc.perform(get("/admin/products").session(standalone)).andExpect(redirectedUrl(HOME));

        when(installations.store(storeId)).thenReturn(java.util.Optional.empty());
        mvc.perform(get(HOME).session(standalone)).andExpect(status().isForbidden());
    }

    @Test void standaloneSupportUsesTheSessionAppAndKeepsEachAppsTicketsSeparate() throws Exception {
        var standalone = new MockHttpSession();
        standalone.setAttribute(ComplementInstallations.SESSION_KEY, storeId);
        when(installations.store(storeId)).thenReturn(stores.findByStoreId(storeId));

        mvc.perform(get("/support/").session(standalone))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Ajuda e suporte")))
                .andExpect(content().string(not(containsString("apps-switcher-trigger"))));
        mvc.perform(post("/support/tickets").param("subject", "Oferta faltando")
                        .param("message", "Preciso de ajuda").param("app", "custom-fields").session(standalone))
                .andExpect(status().is3xxRedirection());
        var ticket = tickets.findByStoreIdOrderByLastMessageAtDesc(storeId).getFirst();
        assertThat(ticket.getApp()).isEqualTo(SupportApp.COMPLEMENTS);
        verify(discord).sendNewTicket(any(), argThat(sent ->
                sent.getApp() == SupportApp.COMPLEMENTS));
        mvc.perform(get("/support/tickets/" + ticket.getId()).session(standalone))
                .andExpect(status().isOk());
        mvc.perform(get("/support/tickets/" + ticket.getId()).session(session))
                .andExpect(redirectedUrl("/support/"));
        mvc.perform(get("/support/").session(session))
                .andExpect(content().string(not(containsString("Oferta faltando"))));
    }

    @Test void classicAppsMenuRequiresBothGrantsAndDirectAccessRequiresComplements() throws Exception {
        when(features.allows(storeId, FeatureAccessProperties.Feature.APPS_MENU)).thenReturn(false);
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("href=\"/admin/apps\""))));
        mvc.perform(get("/admin/apps").session(session)).andExpect(status().isOk());
        when(features.allows(storeId, FeatureAccessProperties.Feature.APPS_MENU)).thenReturn(true);
        when(features.allows(storeId, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).thenReturn(false);
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("href=\"/admin/apps\""))));
        mvc.perform(get("/admin/apps").session(session)).andExpect(status().isForbidden());
        when(features.allows(storeId, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).thenReturn(true);
        mvc.perform(get("/admin").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/admin/apps\"")));
        mvc.perform(get("/admin/apps").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("/styles/complements-classic.css?v=")))
                .andExpect(content().string(not(containsString("merchant-sidebar"))));
    }

    @Test void groupsMultipleComplementsUnderOneProduct() throws Exception {
        optIntoPreview();
        when(catalog.getCatalogProduct(any(), eq(30L))).thenReturn(product(30, 31, "Caneta"));
        mvc.perform(link("21", csrf)).andExpect(redirectedUrl(HOME));
        mvc.perform(post(HOME + "/link").session(session)
                        .param("parentId", "10").param("productId", "30").param("variantId", "31")
                        .param("label", "Adicionar caneta").param("csrf", csrf))
                .andExpect(redirectedUrl(HOME));
        String html = mvc.perform(get(HOME).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).containsOnlyOnce("Produto principal: Agenda")
                .contains("Adicionar passante", "Adicionar caneta", "new?parentId=10");
    }

    private void optIntoPreview() throws Exception {
        when(features.allows(storeId, FeatureAccessProperties.Feature.MERCHANT_INTERFACE_PREVIEW)).thenReturn(true);
        mvc.perform(get(HOME).session(session)).andExpect(status().isOk());
        mvc.perform(post("/admin/interface").session(session).param("choice", "preview")
                        .param("csrf", (String) session.getAttribute("merchantUiCsrf")))
                .andExpect(redirectedUrl("/admin"));
    }

    @Test void linksAndManagesAnOfferOnlyWithinItsStore() throws Exception {
        mvc.perform(get("/admin/apps").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Aplicativos")))
                .andExpect(content().string(containsString("Favoritos")));
        mvc.perform(get(HOME + "/new").session(session).param("parentId","10"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Passante")))
                .andExpect(content().string(not(containsString("Criar complemento"))));
        mvc.perform(get(HOME + "/new").session(session).param("parentId","10").param("productId","20"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("value=\"21\"")));

        mvc.perform(link("999", csrf)).andExpect(flash().attributeExists("error"));
        mvc.perform(link("21", "wrong")).andExpect(status().isForbidden());
        mvc.perform(link("21", csrf).param("subtitle", "Um detalhe especial para sua agenda")).andExpect(redirectedUrl(HOME));
        mvc.perform(link("21", csrf)).andExpect(flash().attributeExists("error"));
        var offer = offers.list(storeId).getFirst();
        assertThat(offer.variantId()).isEqualTo(21);
        assertThat(offer.enabled()).isFalse();
        assertThat(offer.subtitle()).isEqualTo("Um detalhe especial para sua agenda");
        mvc.perform(get(HOME).session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Produto principal: Agenda")))
                .andExpect(content().string(containsString("name=\"accentColor\"")))
                .andExpect(content().string(containsString("value=\"Um detalhe especial para sua agenda\"")));

        MockHttpSession other = merchant("read_products");
        mvc.perform(get(HOME).session(other)).andExpect(content().string(not(containsString("Passante"))));
        mvc.perform(post(HOME + "/" + offer.id() + "/remove").session(other)
                        .param("csrf", (String) other.getAttribute("complementAdminCsrf")))
                .andExpect(flash().attributeExists("error"));
        mvc.perform(post(HOME + "/" + offer.id() + "/update").session(session)
                        .param("csrf", csrf).param("label", "Adicionar passante dourado")
                        .param("subtitle", " ").param("accentColor", "#b03450").param("enabled", "true").param("showImage", "false"))
                .andExpect(redirectedUrl(HOME));
        assertThat(offers.list(storeId).getFirst().label()).isEqualTo("Adicionar passante dourado");
        assertThat(offers.list(storeId).getFirst().subtitle()).isNull();
        assertThat(offers.list(storeId).getFirst().appearance().accentColor()).isEqualTo("#b03450");
        assertThat(offers.list(storeId).getFirst().enabled()).isTrue();
        assertThat(offers.list(storeId).getFirst().appearance().showImage()).isFalse();
        mvc.perform(post(HOME + "/" + offer.id() + "/remove").session(session).param("csrf", csrf))
                .andExpect(redirectedUrl(HOME));
        assertThat(offers.list(storeId)).isEmpty();
    }

    @Test void standaloneStorefrontUsesTheOwnInstallationAndYieldsToTheEnabledIntegration() throws Exception {
        var store = stores.findByStoreId(storeId).orElseThrow();
        offers.link(store, 10, 20, 21, "Passante", null, "pt");
        var offer = offers.list(storeId).getFirst();
        offers.update(storeId, UUID.fromString(offer.id()), offer.label(), null, true,
                new ComplementOffers.Appearance(true, null, null, null, true, true));
        when(installations.store(storeId)).thenReturn(java.util.Optional.of(store));

        String standalone = "/public/complementos/stores/" + storeId + "/products/10";
        mvc.perform(get(standalone)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        store.setUninstalledAt(java.time.Instant.now());
        stores.saveAndFlush(store);
        mvc.perform(get(standalone)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].variantId").value(21));
        mvc.perform(get("/public/complementos/stores/" + (storeId + 1_000_000) + "/products/10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test void storefrontPublishesOnlyEligibleEnabledOffers() throws Exception {
        var store = stores.findByStoreId(storeId).orElseThrow();
        String publicUrl = "/public/stores/" + storeId + "/products/10/complements";
        var marker = product(30, 31, "Marcador");
        var passanteProduct = product(20, 21, "Passante");
        passanteProduct.putArray("images").addObject().put("src", "https://img.example/passante.jpg");
        when(catalog.getCatalogProduct(any(), eq(20L))).thenReturn(passanteProduct);
        when(catalog.getCatalogProduct(any(), eq(30L))).thenReturn(marker);
        offers.link(store, 10, 20, 21, "Passante", null, "pt");
        offers.link(store, 10, 30, 31, "Marcador", null, "pt");
        mvc.perform(get(publicUrl)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        for (var offer : offers.list(storeId)) {
            offers.update(storeId, UUID.fromString(offer.id()), offer.label(), null, true,
                    new ComplementOffers.Appearance(true, null, null, null, true, true));
        }
        mvc.perform(get("/public/stores/" + storeId + "/personalization").param("productId", "10"))
                .andExpect(jsonPath("$.complements").value(true));
        mvc.perform(get(publicUrl)).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[?(@.variantId == 21)].imageUrl").value(
                        org.hamcrest.Matchers.contains("https://img.example/passante.jpg")));
        ((ObjectNode) marker.path("variants").path(0)).put("stock_management", true).put("stock", 0);
        var passante = offers.list(storeId).stream().filter(offer -> offer.productId() == 20L).findFirst().orElseThrow();
        String previewUrl = HOME + "/" + passante.id() + "/preview";
        mvc.perform(get(previewUrl).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.image").value("https://img.example/passante.jpg"))
                .andExpect(jsonPath("$.price").value("12.00"));
        mvc.perform(get(previewUrl).session(merchant("read_products"))).andExpect(status().isNotFound());
        offers.update(storeId, UUID.fromString(passante.id()), "Adicionar passante", "Um detalhe especial", true,
                new ComplementOffers.Appearance(false, "#fff3e5", "#472000", "#b03450", false, false));
        mvc.perform(get(publicUrl)).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].variantId").value(21))
                .andExpect(jsonPath("$.items[0].price").value("12.00"))
                .andExpect(jsonPath("$.items[0].imageUrl").doesNotExist())
                .andExpect(jsonPath("$.items[0].subtitle").value("Um detalhe especial"))
                .andExpect(jsonPath("$.items[0].appearance.backgroundColor").value("#fff3e5"))
                .andExpect(jsonPath("$.items[0].appearance.accentColor").value("#b03450"))
                .andExpect(jsonPath("$.items[0].appearance.roundedCorners").value(false));
        when(features.allows(storeId, FeatureAccessProperties.Feature.PRODUCT_COMPLEMENTS)).thenReturn(false);
        mvc.perform(get(publicUrl)).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test void createsOnlyWithWriteScopeAndDoesNotRepeatAnUncertainRequest() throws Exception {
        UUID request = UUID.randomUUID();
        mvc.perform(create(request)).andExpect(flash().attributeExists("error"));
        verify(catalog, never()).createCatalogProduct(any(), anyMap());

        Store store = stores.findByStoreId(storeId).orElseThrow();
        store.setScope("read_products,write_products");
        stores.saveAndFlush(store);
        mvc.perform(get(HOME + "/new").session(session).param("parentId", "10").param("create", "true"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Criar produto e vincular")));

        when(catalog.createCatalogProduct(any(), anyMap())).thenThrow(new ResourceAccessException("timeout"));
        mvc.perform(create(request)).andExpect(redirectedUrl(HOME)).andExpect(flash().attributeExists("error"));
        mvc.perform(create(request)).andExpect(redirectedUrl(HOME)).andExpect(flash().attributeExists("error"));
        verify(catalog, times(1)).createCatalogProduct(any(), argThat(payload ->
                payload.get("visibility").equals("unlisted")
                && ((Map<?, ?>) ((List<?>) payload.get("variants")).getFirst()).get("price").equals("12.00")));
        assertThat(offers.list(storeId).getFirst().uncertain()).isTrue();
        ObjectNode created = product(20,21,"Passante");
        ((ObjectNode) created.path("variants").path(0)).put("sku","NC-" + request);
        when(catalog.getCatalogProductBySku(any(), eq("NC-" + request))).thenReturn(created);
        mvc.perform(post(HOME + "/" + request + "/recover").session(session).param("csrf", csrf))
                .andExpect(redirectedUrl(HOME)).andExpect(flash().attributeExists("message"));
        assertThat(offers.list(storeId).getFirst().ready()).isTrue();
    }

    private boolean storeTableMissing() throws Exception {
        try (var connection = source.getConnection();
             var tables = connection.getMetaData().getTables(null, null, "product_complement_offers", null)) {
            return !tables.next();
        }
    }

    private MockHttpSession merchant(String scopes) {
        var result = new MockHttpSession();
        var store = new Store();
        store.setStoreId(STORE_IDS.incrementAndGet());
        store.setAccessToken("test");
        store.setScope(scopes);
        store.setPlan(PlanType.FREE);
        store.setStoreCountryCode("BR");
        stores.saveAndFlush(store);
        result.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, store.getStoreId());
        return result;
    }

    private MockHttpServletRequestBuilder link(String variant, String token) {
        return post(HOME + "/link").session(session).param("csrf", token)
                .param("parentId","10").param("productId","20").param("variantId",variant).param("label","Adicionar passante");
    }

    private MockHttpServletRequestBuilder create(UUID request) {
        return post(HOME + "/create").session(session).param("csrf", csrf).param("requestId",request.toString())
                .param("parentId","10").param("label","Adicionar passante")
                .param("name","Passante").param("price","12.00").param("stock","10").param("unlisted","true");
    }

    private static ObjectNode product(long id, long variant, String name) {
        ObjectNode result = JsonNodeFactory.instance.objectNode().put("id",id).put("visibility","visible");
        result.putObject("name").put("pt",name);
        result.putArray("variants").addObject().put("id",variant).put("price","12.00");
        return result;
    }
}
