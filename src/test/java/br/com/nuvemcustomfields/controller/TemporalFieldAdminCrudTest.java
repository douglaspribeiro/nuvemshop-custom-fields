package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.MerchantInterfacePreference.Choice;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.MerchantInterfaceService;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@SpringBootTest(properties = "features.allowed=992201:merchant-interface-preview")
@AutoConfigureMockMvc
@Transactional
class TemporalFieldAdminCrudTest {

    @Autowired MockMvc mvc;
    @Autowired MerchantInterfaceService merchantInterface;
    @Autowired StoreRepository stores;
    @Autowired PersonalizationRuleRepository rules;
    @Autowired PersonalizationFieldRepository fields;
    @Autowired jakarta.persistence.EntityManager em;
    @MockitoBean NuvemshopApiClient api;

    @Test
    void createsReopensAndUpdatesTemporalFieldsThroughAdminCrudInPortuguese() throws Exception {
        var session = setupStore(992201L, "BR");

        mvc.perform(post("/admin/products/5001/fields").session(session)
                        .param("label", "Data de entrega")
                        .param("fieldType", "DATE")
                        .param("required", "true")
                        .param("temporalMin", "2026-12-01")
                        .param("temporalMax", "2026-12-31")
                        .param("temporalDays", "1,2,3,4,5")
                        .param("sortOrder", "0"))
                .andExpect(redirectedUrl("/admin/products/5001/fields"));

        mvc.perform(post("/admin/products/5001/fields").session(session)
                        .param("label", "Horário preferido")
                        .param("fieldType", "TIME")
                        .param("temporalMin", "09:00")
                        .param("temporalMax", "18:00")
                        .param("sortOrder", "1"))
                .andExpect(redirectedUrl("/admin/products/5001/fields"));

        mvc.perform(post("/admin/products/5001/fields").session(session)
                        .param("label", "Agendamento")
                        .param("fieldType", "DATE_TIME")
                        .param("required", "true")
                        .param("temporalMin", "2026-12-01T09:00")
                        .param("temporalMax", "2026-12-31T18:00")
                        .param("temporalDays", "1,3,5")
                        .param("temporalZone", "America/Sao_Paulo")
                        .param("sortOrder", "2"))
                .andExpect(redirectedUrl("/admin/products/5001/fields"));

        em.flush();
        em.clear();

        assertSavedConfigurationAppears(session, "admin/classic/fields");
        assertThat(merchantInterface.choose(992201L, Choice.PREVIEW)).isTrue();
        assertSavedConfigurationAppears(session, "admin/fields");

        var created = fields.findWithRuleByStoreId(992201L).stream()
                .filter(f -> f.getFieldType() == FieldType.DATE_TIME)
                .findFirst().orElseThrow();

        mvc.perform(post("/admin/products/5001/fields/" + created.getId()).session(session)
                        .param("label", "Agendamento atualizado")
                        .param("fieldType", "DATE_TIME")
                        .param("required", "true")
                        .param("temporalMin", "2026-12-05T10:00")
                        .param("temporalMax", "2026-12-20T17:00")
                        .param("temporalDays", "2,4")
                        .param("temporalZone", "America/Fortaleza")
                        .param("sortOrder", "2"))
                .andExpect(redirectedUrl("/admin/products/5001/fields"));

        var updated = fields.findById(created.getId()).orElseThrow();
        assertThat(updated.getLabel()).isEqualTo("Agendamento atualizado");
        assertThat(updated.getTemporalMin()).isEqualTo("2026-12-05T10:00");
        assertThat(updated.getTemporalMax()).isEqualTo("2026-12-20T17:00");
        assertThat(updated.getTemporalDays()).isEqualTo("2,4");
        assertThat(updated.getTemporalZone()).isEqualTo("America/Fortaleza");
    }

    @Test
    void rejectsInvalidTemporalConfigurationWithLocalizedErrorsInPortugueseAndSpanish() throws Exception {
        var ptSession = setupStore(992202L, "BR");
        var ptResult = mvc.perform(post("/admin/products/5001/fields").session(ptSession)
                        .param("label", "Data inválida")
                        .param("fieldType", "DATE")
                        .param("temporalMin", "2026-12-20")
                        .param("temporalMax", "2026-12-10")
                        .param("sortOrder", "0"))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("error"))
                .andReturn();
        assertThat(String.valueOf(ptResult.getModelAndView().getModel().get("error")))
                .contains("Confira os limites, os dias permitidos e o fuso horário.");

        var esSession = setupStore(992203L, "AR");
        var esRangeResult = mvc.perform(post("/admin/products/5001/fields").session(esSession)
                        .param("label", "Fecha inválida")
                        .param("fieldType", "DATE")
                        .param("temporalMin", "2026-12-20")
                        .param("temporalMax", "2026-12-10")
                        .param("sortOrder", "0"))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("error"))
                .andReturn();
        assertThat(String.valueOf(esRangeResult.getModelAndView().getModel().get("error")))
                .contains("Revisá los límites, los días permitidos y la zona horaria.");

        var esZoneResult = mvc.perform(post("/admin/products/5001/fields").session(esSession)
                        .param("label", "Turno inválido")
                        .param("fieldType", "DATE_TIME")
                        .param("temporalZone", "Invalid/Zone")
                        .param("sortOrder", "0"))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("error"))
                .andReturn();
        assertThat(String.valueOf(esZoneResult.getModelAndView().getModel().get("error")))
                .contains("Revisá los límites, los días permitidos y la zona horaria.");
    }

    @Test
    void keepsTodayInTheEditorAndResolvesItForTheStorefront() throws Exception {
        var session = setupStore(992204L, "BR");
        mvc.perform(post("/admin/products/5001/fields").session(session)
                        .param("label", "Agendamento")
                        .param("fieldType", "DATE_TIME")
                        .param("temporalMin", "today")
                        .param("temporalMax", "today")
                        .param("sortOrder", "0"))
                .andExpect(redirectedUrl("/admin/products/5001/fields"));
        em.flush();
        var field = fields.findWithRuleByStoreId(992204L).getFirst();
        assertThat(field.getTemporalMin()).isEqualTo("today");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var response = mapper.readTree(mapper.writeValueAsBytes(
                br.com.nuvemcustomfields.dto.FieldResponse.from(field)));
        var today = java.time.LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo"));
        assertThat(response.path("temporalMin").asText()).isEqualTo(today + "T00:00");
        assertThat(response.path("temporalMax").asText()).isEqualTo(today + "T23:59");
    }

    private void assertSavedConfigurationAppears(MockHttpSession session, String template) throws Exception {
        String html = mvc.perform(get("/admin/products/5001/fields").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name(template))
                .andReturn().getResponse().getContentAsString();
        assertThat(html)
                .contains("2026-12-01")
                .contains("2026-12-31")
                .contains("09:00")
                .contains("18:00")
                .contains("2026-12-01T09:00")
                .contains("America/Sao_Paulo");
    }

    private MockHttpSession setupStore(long storeId, String countryCode) {
        var store = new Store();
        store.setStoreId(storeId);
        store.setStoreName("Loja Temporal " + storeId);
        store.setStoreCountryCode(countryCode);
        store.setAccessToken("tok-" + storeId);
        store.setScope("read_products,read_orders");
        store.setPlan(PlanType.PREMIUM_ULTRA);
        stores.saveAndFlush(store);

        var rule = new PersonalizationRule();
        rule.setStoreId(storeId);
        rule.setProductId(5001L);
        rule.setProductName("Bolo");
        rule.setEnabled(true);
        rules.saveAndFlush(rule);

        var session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, storeId);
        return session;
    }
}
