package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.controller.FeatureAppsMenuModelAdvice;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.restock.RestockAccess;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ExtendedModelMap;

class CashbackPanelControllerTest {
    private final CashbackPanelAccess access = mock(CashbackPanelAccess.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final CashbackPanelController controller = new CashbackPanelController(access, stores);
    private final FeatureAppsMenuModelAdvice menu = new FeatureAppsMenuModelAdvice(
            mock(FeatureAccessProperties.class), mock(RestockAccess.class), access);

    @Test
    void selectorAndDirectRouteUseTheSameInstallationDecisionAndSessionStore() {
        var request = request("/admin");
        var store = new Store();
        store.setStoreId(991L);
        when(access.check(request.getSession(false))).thenReturn(CashbackPanelAccess.Decision.ALLOWED);
        when(stores.findActiveByStoreId(991L)).thenReturn(Optional.of(store));
        assertThat(menu.cashbackPanelVisible(request)).isTrue();

        request.setRequestURI(CashbackPanelAccess.PATH);
        request.addParameter("storeId", "992");
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, response, model)).isEqualTo("cashback/panel");
        assertThat(model).containsEntry("store", store).containsEntry("newMerchantUi", true)
                .containsEntry("cashbackPanelVisible", true);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @ParameterizedTest
    @CsvSource({"DENIED,403,false", "UNAVAILABLE,503,true"})
    void panelDoesNotExposeStoreOrSwitcherOnDenialOrTemporaryError(CashbackPanelAccess.Decision decision,
                                                                  int status, boolean temporary) {
        var request = request("/admin/apps/complements");
        when(access.check(request.getSession(false))).thenReturn(decision);
        assertThat(menu.cashbackPanelVisible(request)).isFalse();

        request.setRequestURI(CashbackPanelAccess.PATH);
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        assertThat(controller.panel(request, response, model)).isEqualTo("cashback/unavailable");
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(model).containsOnlyKeys("cashbackPanelTemporary").containsEntry("cashbackPanelTemporary", temporary);
        verifyNoInteractions(stores);
    }

    private static MockHttpServletRequest request(String path) {
        var request = new MockHttpServletRequest("GET", path);
        request.setSession(CashbackPanelAccessTest.merchant(991L));
        return request;
    }
}
