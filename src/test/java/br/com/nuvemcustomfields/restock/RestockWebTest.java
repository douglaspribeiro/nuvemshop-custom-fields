package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"notifications.ses.host=localhost","notifications.ses.port=1025",
        "notifications.ses.username=test","notifications.ses.password=test","notifications.ses.from=test@example.test"})
@AutoConfigureMockMvc
class RestockWebTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean RestockAccess access;
    @MockitoBean NuvemshopApiClient api;

    @Test void merchantSeesOwnDemandAndBuyerCanCancelFromConfirmation() throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V100__restock.sql")).execute(db.getDataSource());
        var repo = storeRepository;
        var store=new Store();
        store.setStoreId(50421L);
        repo.saveAndFlush(store);
        var other=new Store();
        other.setStoreId(50422L);
        repo.saveAndFlush(other);
        when(access.store(50421L)).thenReturn(Optional.of(store));
        when(access.standalone(50421L)).thenReturn(Optional.of(store));
        when(access.standalone(50422L)).thenReturn(Optional.of(other));
        when(api.getCatalogProduct(store,51L)).thenReturn(json.readTree("""
            {"name":{"pt":"Camiseta Azul M"},"canonical_url":"https://example.com/produtos/camiseta/",
            "variants":[{"id":52,"stock_management":true,"stock":0}]}
            """));
        var body=mvc.perform(post("/avise-me/api/pedidos").contentType("application/json").header("Origin","https://loja.example")
                .content("""
                        {"store":50421,"product":51,"variant":52,"email":"buyer@example.test","consent":true}
                        """)).andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin","*"))
                .andReturn().getResponse().getContentAsString();
        String cancel=json.readTree(body).path("cancellation").asText();
        var merchant=new MockHttpSession();
        merchant.setAttribute(RestockAccess.SESSION,50421L);
        mvc.perform(get("/avise-me/painel?variante=52").session(merchant)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Camiseta Azul M")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Aguardando reposição")));
        merchant.setAttribute(RestockAccess.SESSION,50422L);
        mvc.perform(get("/avise-me/painel?variante=52").session(merchant)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Camiseta Azul M"))));
        mvc.perform(get("/avise-me/cancelar").param("token",cancel)).andExpect(status().isOk());
        mvc.perform(post("/avise-me/cancelar").param("token",cancel)).andExpect(status().isOk());
        mvc.perform(post("/webhooks/restock").content("{}")).andExpect(status().isUnauthorized());
    }
    @Autowired br.com.nuvemcustomfields.repository.StoreRepository storeRepository;
}
