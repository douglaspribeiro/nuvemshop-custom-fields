package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

class LocalConversionEntryTest {
    private final LocalHomologationGuard guard = mock(LocalHomologationGuard.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final ConversionInstallationRepository installations = mock(ConversionInstallationRepository.class);
    private final LocalConversionEntry entry = new LocalConversionEntry(guard, stores, installations);

    @Test
    void fixtureUsesASeparateInstallationAndReplacesThePreviousSession() {
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 10L);
        var response = new MockHttpServletResponse();
        stubFixtureCreation();

        assertThat(entry.enter("allowed", ConversionFixture.AR, request, response))
                .isEqualTo("redirect:/conversion/campaigns");
        var grant = ConversionSession.require(request);
        assertThat(grant.storeId()).isEqualTo(ConversionFixture.AR.storeId);
        assertThat(grant.installationId()).isNotBlank();
        assertThat(grant.csrf()).isNotBlank();
        assertThat(request.getSession().getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)).isNull();
        assertThat(request.getSession().getAttribute(AppLocaleResolver.SESSION_KEY)).isEqualTo(StoreLocale.ES);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void invalidKeyCannotReadAnInstallationOrCreateAStore() {
        var request = new MockHttpServletRequest();
        assertThatThrownBy(() -> entry.enter("invalid", ConversionFixture.BR, request, new MockHttpServletResponse()))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(request.getSession(false)).isNull();
        verifyNoInteractions(stores, installations);
    }

    @Test
    void enteringAgainNeverReactivatesARevokedInstallation() {
        stubFixtureCreation();
        var market = ConversionFixture.BR;
        var first = new MockHttpServletRequest();
        entry.enter("allowed", market, first, new MockHttpServletResponse());
        var credential = ConversionSession.require(first);
        var fixtureCaptor = org.mockito.ArgumentCaptor.forClass(Store.class);
        var installationCaptor = org.mockito.ArgumentCaptor.forClass(ConversionInstallation.class);
        verify(stores).saveAndFlush(fixtureCaptor.capture());
        verify(installations).save(installationCaptor.capture());
        var existing = installationCaptor.getValue();
        assertThat(existing.id()).isEqualTo(credential.installationId());
        existing.revoke(Instant.now());
        when(stores.findByStoreIdForUpdate(market.storeId)).thenReturn(Optional.of(fixtureCaptor.getValue()));
        when(installations.findByStoreId(market.storeId)).thenReturn(Optional.of(existing));
        var second = new MockHttpServletRequest();

        assertThatThrownBy(() -> entry.enter("allowed", market, second, new MockHttpServletResponse()))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(second.getSession(false)).isNull();
        verify(installations, times(1)).save(any());
    }

    private void stubFixtureCreation() {
        when(guard.accepts("allowed")).thenReturn(true);
        when(stores.saveAndFlush(any(Store.class))).thenAnswer(call -> call.getArgument(0));
        when(installations.save(any(ConversionInstallation.class))).thenAnswer(call -> call.getArgument(0));
    }
}
