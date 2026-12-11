package br.com.nuvemcustomfields;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class NuvemshopCustomFieldsApplicationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void contextLoads() {
    }

    @Test
    void configuredRestClientReadsJackson2Responses(@Autowired RestClient.Builder builder) {
        String url = "https://example.test/product";
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(url)).andRespond(withSuccess("{\"id\":42}", MediaType.APPLICATION_JSON));

        JsonNode response = builder.build().get().uri(url).retrieve().body(JsonNode.class);

        assertThat(response).isNotNull();
        assertThat(response.path("id").asInt()).isEqualTo(42);
        server.verify();
    }

    @Test
    void actuatorHealthIsAvailable() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"status\":\"UP\"")));
    }

    @Test
    void rootShowsPublicLandingWithoutStartingInstallation() throws Exception {
        mockMvc.perform(get("/")
                        .header("Host", "campos-personalizados.wzhub.pro"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Cada pedido com os detalhes")))
                .andExpect(content().string(containsString("Instalar grátis na Nuvemshop")));
    }

    @Test
    void adminRedirectWithoutSessionUsesEmbeddedBootstrapLocation() throws Exception {
        mockMvc.perform(get("/admin")
                        .header("Host", "campos-personalizados.wzhub.pro"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/admin/embedded"));
    }

    @Test
    void embeddedAdminBootstrapIsAvailableWithoutSession() throws Exception {
        mockMvc.perform(get("/admin/embedded"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/assets/nuvemshop-admin-nexo.js?v=")))
                .andExpect(content().string(containsString("data-mode=\"bootstrap\"")));
    }

    @Test
    void publicPrivacyPageIsAvailableWithoutSession() throws Exception {
        mockMvc.perform(get("/privacy/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Política de Privacidade")))
                .andExpect(content().string(containsString("Dados tratados")));
    }

    @Test
    void publicSupportPageIsAvailableWithoutSession() throws Exception {
        mockMvc.perform(get("/support/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Suporte")));
    }

    @Test
    void publicMarketingPagesAreAvailableWithoutSession() throws Exception {
        mockMvc.perform(get("/precos/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("R$ 19,99")));
        mockMvc.perform(get("/termos/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Termos de Uso")));
        mockMvc.perform(get("/contato/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Como podemos ajudar?")));
    }

    @Test
    void publicPageAliasesRedirectWithTrailingSlash() throws Exception {
        mockMvc.perform(get("/privacy"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/privacy/"));
        mockMvc.perform(get("/support"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/support/"));
    }
}
