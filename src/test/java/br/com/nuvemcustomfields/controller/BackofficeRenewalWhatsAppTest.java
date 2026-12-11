package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.IntegrationLogRepository;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.PlanEventRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.BuyerFileStorage;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.RenewalFailureEmailService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.ui.ExtendedModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class BackofficeRenewalWhatsAppTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void requiresManualContactWhenCurrentContractHasNoConfirmedPhone(boolean replacedSubscription) {
        long storeId = 42L;
        var store = new Store();
        store.setStoreId(storeId);
        store.setStoreCountryCode("BR");
        var subscription = new PaymentSubscription();
        subscription.setStoreId(storeId);
        if (replacedSubscription) {
            subscription.setProviderSubscriptionId("previous");
            subscription.capturePayerPhone("+5511999999999");
        }
        subscription.setProviderSubscriptionId("current");

        var stores = mock(StoreRepository.class);
        when(stores.findByStoreId(storeId)).thenReturn(Optional.of(store));
        var subscriptions = mock(PaymentSubscriptionRepository.class);
        when(subscriptions.findByStoreId(storeId)).thenReturn(Optional.of(subscription));
        var api = mock(NuvemshopApiClient.class);
        when(api.getStoreContactPhones(store)).thenReturn(List.of("+5511988888888"));
        var renewals = mock(RenewalFailureEmailService.class);
        when(renewals.preview(storeId)).thenReturn(new RenewalFailureEmailService.Notice(
                true, null, "owner@example.test", "Renovação", "Aviso", "current", "Planos", "/plans"));
        var controller = new BackofficeController(null, stores, mock(PlanEventRepository.class), null,
                mock(IntegrationLogRepository.class), null, null, null, null, subscriptions,
                null, null, "test", null, null, renewals, api);
        var storage = mock(BuyerFileStorage.class);
        when(storage.forStore(storeId)).thenReturn(storage);
        ReflectionTestUtils.setField(controller, "buyerFileStorageRouter", storage);

        var model = new ExtendedModelMap();
        controller.store(storeId, model, new MockHttpSession());

        assertThat(model.get("renewalWhatsAppMessage")).asString().contains("renovação");
        assertThat(model.get("renewalWhatsAppUrl")).isNull();
        verify(api, never()).getStoreContactPhones(any());
    }
}
