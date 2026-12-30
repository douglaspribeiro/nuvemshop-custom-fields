package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import br.com.nuvemcustomfields.service.PlanLimitService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminBillingControllerTest {
    private static final long STORE_ID = 42L;

    @Mock AdminStoreService stores;
    @Mock PaymentSubscriptionService payments;
    @Mock PlanLimitService planLimits;
    @InjectMocks AdminController controller;

    private final MockHttpSession session = new MockHttpSession();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final ExtendedModelMap model = new ExtendedModelMap();
    private final PaymentSubscription subscription = new PaymentSubscription();

    @BeforeEach
    void setUp() {
        var store = new Store();
        store.setStoreId(STORE_ID);
        subscription.setStoreId(STORE_ID);
        when(stores.requireCurrentStore(session)).thenReturn(store);
        when(payments.find(STORE_ID)).thenReturn(Optional.of(subscription));
    }

    @Test
    void pendingPixShowsCancellationAndDisablesCaching() {
        subscription.setProvider(PaymentProviderType.EFI_PIX);
        subscription.setStatus(PaymentSubscriptionStatus.PENDING);
        subscription.setExternalReference("pix-attempt");

        assertThat(controller.billing(session, model, response)).isEqualTo("admin/billing");

        assertThat(model.get("pixCancelToken")).isInstanceOf(UUID.class);
        assertThat(model.get("paymentMethodUpdate")).isEqualTo(false);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void overdueCreemSubscriptionOffersPaymentMethodUpdateWithoutPixCancellation() {
        subscription.setProvider(PaymentProviderType.CREEM);
        subscription.setProviderSubscriptionId("subscription");
        subscription.setStatus(PaymentSubscriptionStatus.PAST_DUE);

        assertThat(controller.billing(session, model, response)).isEqualTo("admin/billing");

        assertThat(model).containsEntry("paymentMethodUpdate", true).doesNotContainKey("pixCancelToken");
    }
}
