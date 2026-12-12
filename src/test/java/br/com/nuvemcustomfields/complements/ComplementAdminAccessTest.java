package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.StorefrontCache;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ComplementAdminAccessTest {
    private final StoreRepository stores = mock(StoreRepository.class);
    private final ComplementInstallations installations = mock(ComplementInstallations.class);
    private final Messages messages = mock(Messages.class);
    private final ComplementAdminAccess access =
            new ComplementAdminAccess(new AdminStoreService(stores, messages), installations);

    @Test
    void catalogReadsAndWritesUseTheScopesOfTheSessionInstallation() {
        Store nc = store(42L, "nc-token", "read_products,write_products");
        Store complements = store(42L, "complements-token", "read_products");
        when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(nc));
        when(installations.store(42L)).thenReturn(Optional.of(complements));
        var catalog = mock(NuvemshopApiClient.class);
        var jdbc = mock(JdbcTemplate.class);
        var offers = new ComplementOffers(jdbc, catalog, mock(StorefrontCache.class));
        var controller = new ComplementAdminController(access, catalog, offers, messages, mock(NuvemshopProperties.class));
        var ncSession = ncSession(42L);
        var ownSession = ownSession(42L);

        var pilotModel = new ExtendedModelMap();
        controller.newOffer(null, null, false, 1, null, ncSession, Locale.ROOT, pilotModel);
        verify(catalog).listProducts(nc, 1, 30, null);
        assertThat(pilotModel.get("canCreate")).isEqualTo(true);
        assertThat(access.require(ncSession).origin()).isEqualTo(ComplementAdminAccess.Origin.NC_PILOT);

        var ownModel = new ExtendedModelMap();
        controller.newOffer(null, null, false, 1, null, ownSession, Locale.ROOT, ownModel);
        verify(catalog).listProducts(complements, 1, 30, null);
        assertThat(ownModel.get("canCreate")).isEqualTo(false);
        assertThat(access.require(ownSession).origin()).isEqualTo(ComplementAdminAccess.Origin.STANDALONE);

        var flash = new RedirectAttributesModelMap();
        when(messages.get("complements.error.scope")).thenReturn("Write scope required");
        controller.create(UUID.randomUUID(), 1L, "Complemento", null, null,
                (String) ownModel.get("csrf"), ownSession, Locale.ROOT, flash);
        assertThat(flash.getFlashAttributes().get("error")).isEqualTo("Write scope required");
        verifyNoMoreInteractions(catalog);
        verifyNoInteractions(jdbc);
    }

    @Test
    void revokedOwnSessionCannotFallBackToNcOrToAnotherStoreWithTheSameEmail() {
        Store nc = store(42L, "nc-token", "write_products");
        Store other = store(99L, "other-complements-token", "read_products");
        when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(nc));
        when(installations.store(99L)).thenReturn(Optional.of(other));
        var revokedSession = ownSession(42L);
        revokedSession.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 42L);

        assertThatThrownBy(() -> access.require(revokedSession))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(stores);
        assertThat(access.require(ncSession(42L)).store()).isSameAs(nc);
        assertThat(access.require(ownSession(99L)).store()).isSameAs(other);
    }

    @Test
    void standaloneRemainsAvailableWhenNcIsUninstalled() {
        Store complements = store(42L, "complements-token", "read_products");
        when(installations.store(42L)).thenReturn(Optional.of(complements));

        assertThat(access.require(ownSession(42L)).store()).isSameAs(complements);
        assertThatThrownBy(() -> access.require(ncSession(42L))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> access.require(ownSession(99L))).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void standaloneRequiresCatalogScopeAndWritingImpliesReading() {
        Store withoutCatalog = store(42L, "complements-token", "read_orders");
        Store withWriteScope = store(99L, "other-complements-token", "write_products");
        when(installations.store(42L)).thenReturn(Optional.of(withoutCatalog));
        when(installations.store(99L)).thenReturn(Optional.of(withWriteScope));

        assertThatThrownBy(() -> access.require(ownSession(42L)).catalogStore())
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(access.require(ownSession(99L)).catalogStore()).isSameAs(withWriteScope);
    }

    private static MockHttpSession ncSession(long storeId) {
        var session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, storeId);
        return session;
    }

    private static MockHttpSession ownSession(long storeId) {
        var session = new MockHttpSession();
        session.setAttribute(ComplementInstallations.SESSION_KEY, storeId);
        return session;
    }

    private static Store store(long id, String token, String scope) {
        var store = new Store();
        store.setStoreId(id);
        store.setStoreEmail("merchant@example.test");
        store.setAccessToken(token);
        store.setScope(scope);
        return store;
    }
}
