package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.*;
import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.repository.*;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.LocalNuvemshopApiClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpSession;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:local_homolog;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.driverClassName=org.h2.Driver",
        "local.homologation.access-key=local-key-12345678901234567890","payments.efi.enabled=false"})
@ActiveProfiles({"docker","local-homolog"})
@AutoConfigureMockMvc
class LocalHomologationTest {
    @Autowired MockMvc mvc;
    @Autowired StoreRepository stores;
    @Autowired NuvemshopApiClient api;
    @Autowired PaymentRoutingRuleRepository routes;
    @Autowired org.springframework.core.env.Environment environment;
    @Test void localHttpSessionCookiesDoNotRequireHttps(){
        assertThat(environment.getProperty("server.servlet.session.cookie.secure",Boolean.class)).isFalse();
        assertThat(environment.getProperty("server.servlet.session.cookie.same-site")).isEqualTo("lax");
        assertThat(environment.getProperty("server.address")).isEqualTo("127.0.0.1");
    }
    @Test void protectedEntryCreatesFixtureAndSessionWithoutOAuth() throws Exception{
        mvc.perform(get("/local/homologacao")).andExpect(status().isOk());
        mvc.perform(post("/local/homologacao").param("accessKey","wrong")).andExpect(status().isForbidden());
        var previous=new MockHttpSession();previous.setAttribute(BackofficeSessionInterceptor.SESSION_KEY,true);
        var result=mvc.perform(post("/local/homologacao").session(previous).param("accessKey","local-key-12345678901234567890"))
                .andExpect(redirectedUrl("/admin")).andReturn();
        assertThat(previous.isInvalid()).isTrue();var session=(MockHttpSession)result.getRequest().getSession();
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(LocalHomologationGuard.STORE_ID);
        assertThat(session.getAttribute(BackofficeSessionInterceptor.SESSION_KEY)).isNull();
        var store=stores.findByStoreId(LocalHomologationGuard.STORE_ID).orElseThrow();
        assertThat(store.getScope()).contains("read_orders");
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);assertThat(api).isInstanceOf(LocalNuvemshopApiClient.class);
        assertThat(api.listProducts(store,1,50,null).items()).hasSize(3);
        String dashboard=mvc.perform(get("/admin").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(dashboard).contains("HOMOLOGAÇÃO LOCAL","Sugerir uma melhoria");
        assertThat(routes.findByCountryCodeIgnoreCase("BR").orElseThrow().getEnvironment()).isEqualTo(PaymentEnvironment.SANDBOX);
        assertThat(routes.findByCountryCodeIgnoreCase("BR").orElseThrow().isEnabled()).isFalse();
        mvc.perform(get("/admin/products").session(session)).andExpect(status().isOk());
        mvc.perform(post("/local/homologacao").param("accessKey","local-key-12345678901234567890")).andExpect(redirectedUrl("/admin"));
        assertThat(stores.findAll().stream().filter(s->s.getStoreId().equals(LocalHomologationGuard.STORE_ID)).count()).isEqualTo(1);
    }
    @Test void localTemplateCanBeReviewedAndAppliedToAFixtureProduct() throws Exception {
        var result=mvc.perform(post("/local/homologacao").param("accessKey","local-key-12345678901234567890"))
                .andExpect(redirectedUrl("/admin")).andReturn();
        var session=(MockHttpSession)result.getRequest().getSession();
        var store=stores.findByStoreId(LocalHomologationGuard.STORE_ID).orElseThrow();
        assertThat(api.getProduct(store,900001L).name()).isEqualTo("Caneca de teste");
        assertThatThrownBy(() -> api.getProduct(store,123L)).hasMessage("template.product.invalid");
        var created=mvc.perform(post("/admin/templates").session(session).header("X-NCF-Action","template-write")
                .contentType("application/json").content("{\"name\":\"Modelo local\",\"fields\":[{\"label\":\"Nome\",\"fieldType\":\"TEXT\",\"required\":false,\"maxLength\":40}]}"))
                .andExpect(status().isOk()).andReturn();
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        String key=mapper.readTree(created.getResponse().getContentAsString()).path("key").asText();
        var review=mvc.perform(get("/admin/templates/review").session(session).param("key",key).param("productId","900001"))
                .andExpect(status().isOk()).andExpect(view().name("admin/template-review")).andReturn();
        var preview=(br.com.nuvemcustomfields.service.StoreTemplateService.Preview)review.getModelAndView().getModel().get("preview");
        String body=mapper.writeValueAsString(java.util.Map.of("key",key,"productId",900001,"mode","APPEND",
                "confirmed",false,"requestId",java.util.UUID.randomUUID().toString(),"reviewToken",preview.reviewToken()));
        mvc.perform(post("/admin/templates/apply").session(session).header("X-NCF-Action","template-write")
                .contentType("application/json").content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.redirect").value("/admin/products/900001/fields"));
        mvc.perform(get("/public/stores/"+store.getStoreId()+"/personalization").param("productId","900001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fields[0].label").value("Nome"));
    }

    @Test void temporalTemplateIsSavedAppliedAndPublished() throws Exception {
        var entry = mvc.perform(post("/local/homologacao").param("accessKey", "local-key-12345678901234567890"))
                .andExpect(redirectedUrl("/admin")).andReturn();
        var session = (MockHttpSession) entry.getRequest().getSession();
        var owner = stores.findByStoreId(LocalHomologationGuard.STORE_ID).orElseThrow();
        owner.setPlan(PlanType.PREMIUM_ULTRA);
        stores.saveAndFlush(owner);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String definitions = """
            {"name":"Temporal local","fields":[
              {"label":"Data","fieldType":"DATE","maxLength":40,"required":true,"temporalMin":"2028-02-29","temporalMax":"2028-03-07","temporalDays":"2"},
              {"label":"Hora","fieldType":"TIME","maxLength":40,"required":true,"temporalMin":"09:00","temporalMax":"18:00"},
              {"label":"Data e hora","fieldType":"DATE_TIME","maxLength":40,"required":true,"temporalZone":"America/New_York"}
            ]}
            """;
        var created = mvc.perform(post("/admin/templates").session(session).header("X-NCF-Action", "template-write")
                .contentType("application/json").content(definitions)).andExpect(status().isOk()).andReturn();
        String key = mapper.readTree(created.getResponse().getContentAsString()).path("key").asText();
        var review = mvc.perform(get("/admin/templates/review").session(session).param("key", key).param("productId", "900002"))
                .andExpect(status().isOk()).andReturn();
        var preview = (br.com.nuvemcustomfields.service.StoreTemplateService.Preview) review.getModelAndView().getModel().get("preview");
        String body = mapper.writeValueAsString(java.util.Map.of("key", key, "productId", 900002, "mode", "REPLACE",
                "confirmed", true, "requestId", java.util.UUID.randomUUID().toString(), "reviewToken", preview.reviewToken()));
        mvc.perform(post("/admin/templates/apply").session(session).header("X-NCF-Action", "template-write")
                .contentType("application/json").content(body)).andExpect(status().isOk());
        mvc.perform(get("/public/stores/" + LocalHomologationGuard.STORE_ID + "/personalization").param("productId", "900002"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields[0].fieldType").value("DATE"))
                .andExpect(jsonPath("$.fields[0].temporalMin").value("2028-02-29"))
                .andExpect(jsonPath("$.fields[0].temporalDays").value("2"))
                .andExpect(jsonPath("$.fields[1].fieldType").value("TIME"))
                .andExpect(jsonPath("$.fields[1].temporalMax").value("18:00"))
                .andExpect(jsonPath("$.fields[2].fieldType").value("DATE_TIME"))
                .andExpect(jsonPath("$.fields[2].temporalZone").value("America/New_York"));
        owner.setPlan(PlanType.FREE);
        stores.saveAndFlush(owner);
    }

}
