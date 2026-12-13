package br.com.nuvemcustomfields.controller;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FeatureAppsMenuModelAdviceTest {
    private final StoreRepository stores = mock(StoreRepository.class);
    private final EfiScheduledPixGateway gateway = mock(EfiScheduledPixGateway.class);

    @ParameterizedTest
    @CsvSource({"BR,false,true,false", "BR,false,false,false", "BR,true,false,true", "BR,true,true,true",
            "AR,false,true,false", "MX,true,true,false", "CL,true,false,false", "CO,false,false,false",
            ",false,true,false", ",true,true,false"})
    void requiresBrazilAndGlobalFlagEvenWithLegacyGrants(String country, boolean global, boolean grant, boolean expected) {
        var store = new Store();
        store.setStoreId(42L);
        store.setStoreCountryCode(country);
        when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(store));
        when(gateway.configured()).thenReturn(true);
        var features = new FeatureAccessProperties(grant ? "42:scheduled-pix" : "", global);
        var release = new ReleaseFlagFixture();
        release.set(SCHEDULED_PIX_ENROLLMENT, global);
        var advice = new FeatureAppsMenuModelAdvice(features, gateway, stores, null, release.flags());

        assertThat(advice.scheduledPixVisible(request(42L))).isEqualTo(expected);
    }

    @Test
    void hidesMenuWithoutGatewaySessionOrResolvedStore() {
        var advice = new FeatureAppsMenuModelAdvice(new FeatureAccessProperties("42:scheduled-pix", true),
                gateway, stores, null, new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags());
        assertThat(advice.scheduledPixVisible(request(42L))).isFalse();
        verifyNoInteractions(stores);
        when(gateway.configured()).thenReturn(true);
        assertThat(advice.scheduledPixVisible(new MockHttpServletRequest())).isFalse();
        assertThat(advice.scheduledPixVisible(request(0L))).isFalse();
        assertThat(advice.scheduledPixVisible(request(42L))).isFalse();
        verify(stores).findActiveByStoreId(42L);
    }

    private static MockHttpServletRequest request(long storeId) {
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, storeId);
        return request;
    }
}
