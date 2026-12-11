package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderFilesLinkControllerTest {
    final StoreRepository stores=mock(StoreRepository.class);
    final OrderFilesLinkController controller=new OrderFilesLinkController(stores);
    @Test void authenticatedOwnerGoesDirectlyToTheSelectedOrderAndCannotSwitchStores(){
        var session=new MockHttpSession();session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY,42L);
        when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(new Store()));
        assertThat(controller.open(42,300,session)).isEqualTo("redirect:/admin/buyer-uploads?orderId=300");
        assertThatThrownBy(()->controller.open(43,300,session)).isInstanceOf(ResponseStatusException.class);
    }
    @Test void parametersDoNotAuthenticateAndPendingNavigationRequiresTheSameVerifiedStore(){
        var session=new MockHttpSession();
        assertThat(controller.open(42,300,session)).isEqualTo("redirect:/admin/embedded");
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();
        assertThat(OrderFilesLinkController.afterAuthentication(session,42)).isEqualTo("/admin/buyer-uploads?orderId=300");
        assertThat(OrderFilesLinkController.afterAuthentication(session,42)).isEqualTo("/admin");
        controller.open(42,300,session);
        assertThat(OrderFilesLinkController.afterAuthentication(session,43)).isEqualTo("/admin");
        assertThatThrownBy(()->controller.open(42,-1,session)).isInstanceOf(ResponseStatusException.class);
    }
    @Test void verifiedNexoAndOauthSessionsResumeTheOrderLink(){
        var session=new MockHttpSession();var store=new Store();store.setStoreId(42L);
        when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(store));
        var nexo=mock(br.com.nuvemcustomfields.service.NexoSessionTokenService.class);
        when(nexo.requireStoreId("verified-token")).thenReturn(42L);
        controller.open(42,300,session);
        var embedded=new AdminEmbeddedController(null,stores,nexo);
        assertThat(embedded.createSession(new AdminEmbeddedController.NexoSessionRequest("verified-token"),session).getBody())
                .containsEntry("redirect","/admin/buyer-uploads?orderId=300");
        session=new MockHttpSession();controller.open(42,300,session);
        var oauth=mock(br.com.nuvemcustomfields.service.NuvemshopAuthService.class);
        when(oauth.exchangeCodeAndUpsertStore("verified-code")).thenReturn(store);
        assertThat(new AuthController(oauth).callback("verified-code",null,session).getUrl()).isEqualTo("/admin/buyer-uploads?orderId=300");
    }

    @Test void productLinkAcceptsPartnerParametersAndRequiresTheMatchingStore() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var session = new MockHttpSession();
        String link = "/nuvemshop/product-fields?locale=pt&store=8503145&id=387205634";
        String editor = "/admin/products/387205634/fields";

        mvc.perform(get(link).session(session)).andExpect(redirectedUrl("/admin/embedded"));
        assertThat(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();
        assertThat(OrderFilesLinkController.afterAuthentication(session, 8503146L)).isEqualTo("/admin");
        mvc.perform(get(link).session(session)).andExpect(redirectedUrl("/admin/embedded"));
        assertThat(OrderFilesLinkController.afterAuthentication(session, 8503145L)).isEqualTo(editor);

        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 8503145L);
        when(stores.findActiveByStoreId(8503145L)).thenReturn(Optional.of(new Store()));
        mvc.perform(get(link).session(session)).andExpect(redirectedUrl(editor));
        mvc.perform(get("/nuvemshop/product-fields?store=8503146&id=387205634").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(get("/nuvemshop/product-fields?store=8503145&id=0").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test void newTabStartsAnAuthenticatedSessionUsingSameOriginPost() throws Exception {
        var nexo = mock(br.com.nuvemcustomfields.service.NexoSessionTokenService.class);
        var store = new Store();
        store.setStoreId(42L);
        when(nexo.requireStoreId("verified-token")).thenReturn(42L);
        when(nexo.requireStoreId("invalid")).thenThrow(new IllegalArgumentException());
        when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(store));
        String location = "https://nc-stag.wzhub.pro/admin/nexo/open-tab";
        String origin = "https://nc-stag.wzhub.pro";
        var properties = mock(br.com.nuvemcustomfields.properties.NuvemshopProperties.class);
        when(properties.appBaseUrl()).thenReturn(origin + "/");
        var mvc = MockMvcBuilders.standaloneSetup(new AdminEmbeddedController(properties, stores, nexo)).build();

        mvc.perform(post(location).header("Origin", "https://other.example")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", "verified-token"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(nexo);
        mvc.perform(post(location).header("Origin", origin)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", "invalid"))
                .andExpect(status().isUnauthorized());
        var response = mvc.perform(post(location).header("Origin", origin)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", "verified-token"))
                .andExpect(redirectedUrl("/admin")).andReturn();
        assertThat(response.getRequest().getSession().getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isEqualTo(42L);
    }

    @Test void contextualLinksPreserveTheSelectionThroughAuthentication() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var session = new MockHttpSession();
        mvc.perform(get("/nuvemshop/order-answers?locale=pt&store=42&id=300").session(session))
                .andExpect(redirectedUrl("/admin/embedded"));
        assertThat(OrderFilesLinkController.afterAuthentication(session, 42)).isEqualTo("/admin/dashboard?orderId=300");
        mvc.perform(get("/nuvemshop/orders-export?locale=pt&store=42&id=300&id=301&id=300").session(session))
                .andExpect(redirectedUrl("/admin/embedded"));
        assertThat(OrderFilesLinkController.afterAuthentication(session, 42))
                .isEqualTo("/admin/dashboard/export.csv?orderId=300&orderId=301");
        mvc.perform(get("/nuvemshop/orders-export?locale=pt&store=42").session(session))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/nuvemshop/product-template?locale=pt&store=42&id=123").session(session))
                .andExpect(redirectedUrl("/admin/embedded"));
        assertThat(OrderFilesLinkController.afterAuthentication(session, 42)).isEqualTo("/admin/templates?productId=123");
    }
}
