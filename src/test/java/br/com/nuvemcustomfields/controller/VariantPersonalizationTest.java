package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.dto.FieldForm;
import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "features.allowed=99002021:merchant-interface-preview,99002022:merchant-interface-preview")
@AutoConfigureMockMvc
@Transactional
class VariantPersonalizationTest {
    @Autowired StoreRepository stores;
    @Autowired PersonalizationAdminService admin;
    @Autowired MockMvc mvc;
    @Autowired MerchantInterfaceService merchantInterface;
    @Autowired jakarta.persistence.EntityManager em;
    @MockitoBean NuvemshopApiClient api;

    @Test void savesReloadsPublishesConditionAndWarnsAboutDeletedVariants() throws Exception {
        var store=new Store();store.setStoreId(99002021L);store.setStoreCountryCode("BR");store.setPlan(PlanType.PREMIUM_PLUS);
        stores.saveAndFlush(store);admin.ensureRule(store.getStoreId(),456L,"Camiseta");
        var field=new FieldForm();field.setLabel("Nome");field.setRequired(true);admin.addField(store.getStoreId(),456L,field);
        var session=new MockHttpSession();session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY,store.getStoreId());
        when(api.listProductVariants(any(Store.class),eq(456L))).thenReturn(List.of(new NuvemshopApiClient.ProductVariant(101L,"","50.00")));
        mvc.perform(get("/admin/products/456/fields").session(session)).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("variant-panel"))));
        when(api.listProductVariants(any(Store.class),eq(456L))).thenReturn(List.of(
            new NuvemshopApiClient.ProductVariant(101L,"P / Sem personalização","50.00"),
            new NuvemshopApiClient.ProductVariant(102L,"P / Com personalização","60.00")));
        mvc.perform(post("/admin/products/456/variants").session(session).param("restricted","true").param("variantIds","102"))
            .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("message"));
        em.flush();em.clear();
        var rule=admin.requireRuleWithFields(store.getStoreId(),456L);
        assertThat(rule.isVariantRestricted()).isTrue();assertThat(rule.getVariantIds()).containsExactly(102L);
        mvc.perform(get("/public/stores/99002021/personalization").param("productId","456"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.variantRestricted").value(true)).andExpect(jsonPath("$.variantIds[0]").value(102));
        when(api.listProductVariants(any(Store.class),eq(456L))).thenReturn(List.of(new NuvemshopApiClient.ProductVariant(101L,"Sem","50.00")));
        var html=mvc.perform(get("/admin/products/456/fields").session(session)).andExpect(status().isOk()).andExpect(view().name("admin/classic/fields")).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("102", "Variantes selecionadas foram removidas");
        assertThat(merchantInterface.choose(store.getStoreId(), MerchantInterfacePreference.Choice.PREVIEW)).isTrue();
        mvc.perform(get("/admin/products/456/fields").session(session))
            .andExpect(status().isOk()).andExpect(view().name("admin/fields"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Variantes selecionadas foram removidas")));
        when(api.listProductVariants(any(Store.class),eq(456L))).thenReturn(List.of(new NuvemshopApiClient.ProductVariant(101L,"","50.00")));
        var singleHtml=mvc.perform(get("/admin/products/456/fields").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(singleHtml).contains("Remover condição").doesNotContain("Escolher variantes", "variant-panel");
        mvc.perform(post("/admin/products/456/variants").session(session).param("restricted","true").param("variantIds","102"))
            .andExpect(flash().attributeExists("error"));
        assertThat(admin.requireRuleWithFields(store.getStoreId(),456L).getVariantIds()).containsExactly(102L);
    }

    @Test void editsExactCombinationsIndependentlyAndPreservesSharedFields() throws Exception {
        var store = new Store();
        store.setStoreId(99002022L);
        store.setStoreCountryCode("BR");
        store.setPlan(PlanType.PREMIUM_ULTRA);
        stores.saveAndFlush(store);
        admin.ensureRule(store.getStoreId(), 455L, "Camiseta");
        var firstProductField = new FieldForm();
        firstProductField.setLabel("Nome na camiseta");
        admin.addField(store.getStoreId(), 455L, firstProductField);
        admin.ensureRule(store.getStoreId(), 456L, "Chuteira");
        var field = new FieldForm();
        field.setLabel("Nome compartilhado");
        admin.addField(store.getStoreId(), 456L, field);
        var session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, store.getStoreId());
        when(api.listProductVariants(any(Store.class), eq(456L))).thenReturn(List.of(
                new NuvemshopApiClient.ProductVariant(101L, "Pink / 38", "50.00"),
                new NuvemshopApiClient.ProductVariant(102L, "Pink / 39", "50.00"),
                new NuvemshopApiClient.ProductVariant(103L, "Amarelo / 38", "50.00")));
        var sharedEditor = mvc.perform(get("/admin/products/456/fields").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(sharedEditor).contains("name=\"variantId\"", "Pink / 39", "Amarelo / 38",
                        "Escolha por qual combinação começar", "Clique em Salvar seleção")
                .doesNotContain("data-variant-editor=");
        mvc.perform(post("/admin/products/456/variants").session(session)
                        .param("restricted", "true").param("variantIds", "101"))
                .andExpect(flash().attributeExists("message"));
        mvc.perform(post("/admin/products/456/variants").session(session)
                        .param("restricted", "true").param("independent", "true").param("variantId", "103"))
                .andExpect(redirectedUrl("/admin/products/456/fields?variantId=103"))
                .andExpect(flash().attributeExists("message"));

        var classic = mvc.perform(get("/admin/products/456/fields").session(session).param("variantId", "103"))
                .andExpect(status().isOk()).andExpect(view().name("admin/classic/fields"))
                .andReturn().getResponse().getContentAsString();
        assertThat(classic).doesNotContain("Personalização pausada pelo plano", "Reativar assinatura");
        assertThat(merchantInterface.choose(store.getStoreId(), MerchantInterfacePreference.Choice.PREVIEW)).isTrue();
        var preview = mvc.perform(get("/admin/products/456/fields").session(session).param("variantId", "103"))
                .andExpect(status().isOk()).andExpect(view().name("admin/fields"))
                .andReturn().getResponse().getContentAsString();
        assertThat(preview).contains("Crie o primeiro campo", "sem limite de campos",
                        "Escolha a combinação para editar", "data-variant-editor=\"/admin/products/456/fields\"")
                .doesNotContain("Personalização pausada pelo plano", "Reativar assinatura", "Clique em Salvar seleção");

        mvc.perform(post("/admin/products/456/fields").session(session)
                        .param("variantId", "101").param("label", "Nome Pink").param("fieldType", "TEXT"))
                .andExpect(redirectedUrl("/admin/products/456/fields?variantId=101"));
        var pink = mvc.perform(get("/admin/products/456/fields").session(session).param("variantId", "101"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(pink).contains("Nome Pink");
        var otherSize = mvc.perform(get("/admin/products/456/fields").session(session).param("variantId", "102"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(otherSize).doesNotContain("Nome Pink");
        mvc.perform(post("/admin/products/456/fields").session(session)
                        .param("variantId", "103").param("label", "Nome Amarelo").param("fieldType", "TEXT"))
                .andExpect(redirectedUrl("/admin/products/456/fields?variantId=103"));
        em.flush();
        em.clear();
        mvc.perform(get("/public/stores/99002022/personalization").param("productId", "456"))
                .andExpect(jsonPath("$.fields").isEmpty())
                .andExpect(jsonPath("$.variantFields.101[0].label").value("Nome Pink"))
                .andExpect(jsonPath("$.variantFields.102").doesNotExist())
                .andExpect(jsonPath("$.variantFields.103[0].label").value("Nome Amarelo"));

        long pinkField = admin.requireRuleWithFields(store.getStoreId(), 456L).fieldsForVariant(101L).getFirst().getId();
        mvc.perform(post("/admin/products/456/fields/" + pinkField + "/delete").session(session)
                        .param("variantId", "103")).andExpect(status().isNotFound());
        mvc.perform(post("/admin/products/456/variants").session(session).param("independent", "true"))
                .andExpect(flash().attributeExists("message"));
        var rule = admin.requireRuleWithFields(store.getStoreId(), 456L);
        assertThat(rule.activeFields()).extracting(PersonalizationField::getLabel).containsExactly("Nome compartilhado");
        assertThat(rule.fieldsForVariant(103L)).extracting(PersonalizationField::getLabel).containsExactly("Nome Amarelo");
    }
}
