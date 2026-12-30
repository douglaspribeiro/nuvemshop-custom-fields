package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.payment.*;
import br.com.nuvemcustomfields.properties.MercadoPagoProperties;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.PaymentAttemptRepository;
import br.com.nuvemcustomfields.repository.PlanEventRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.RenewalFailureEmailRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentCaptor;

class PaymentSubscriptionServiceTest {
    private final StoreRepository stores = mock(StoreRepository.class);
    private final PaymentSubscriptionRepository subscriptions = mock(PaymentSubscriptionRepository.class);
    private final PlanEventRepository events = mock(PlanEventRepository.class);
    private final PaymentGatewayRouter router = mock(PaymentGatewayRouter.class);
    private final PaymentGateway gateway = mock(PaymentGateway.class);
    private final EfiGateway efi = mock(EfiGateway.class);
    private final PaymentNotificationService paymentNotifications = mock(PaymentNotificationService.class);
    private final NuvemshopProperties nuvemshopProperties = mock(NuvemshopProperties.class);
    private final PaymentSubscriptionService service = new PaymentSubscriptionService(
            stores, subscriptions, events, router, mock(NuvemshopApiClient.class), nuvemshopProperties,
            new MercadoPagoProperties(true, "https://api.example.com", "token", "secret", 3,
            new BigDecimal("19.99"), new BigDecimal("29.99")), efi, paymentNotifications
    );

    @Test
    void pendingPixCancelRechecksTheSessionAttemptAfterAcquiringTheStoreLock() {
        var newer = local();
        newer.setProvider(PaymentProviderType.EFI_PIX);
        newer.setStatus(PaymentSubscriptionStatus.PENDING);
        newer.setAccessActive(false);
        newer.setExternalReference("newer-attempt");
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store()));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(newer));

        assertThat(service.cancelPendingEfiPix(123L, "previous-attempt")).isFalse();

        var order = inOrder(stores, subscriptions);
        order.verify(stores).findActiveByStoreIdForUpdate(123L);
        order.verify(subscriptions).findByStoreId(123L);
        order.verifyNoMoreInteractions();
        verifyNoInteractions(router);
        assertThat(newer.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
    }

    @Test
    void pendingPixCancelRequiresAnAttemptAndClosesItOnlyOnceEvenBeforeExpiry() {
        var pix = mock(EfiScheduledPixGateway.class);
        assertThat(service.cancelPendingEfiPix(123L, null)).isFalse();
        assertThat(service.cancelPendingEfiPix(123L, " ")).isFalse();
        verifyNoInteractions(stores, subscriptions, router);

        var pending = configurePendingPixForCardCheckout();
        when(router.configured(PaymentProviderType.EFI_PIX)).thenReturn(true);
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(pix);
        when(pix.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        when(pix.closePending(123L, "pix-a", "cancelada", false)).thenReturn(Optional.empty());
        pending.setPendingStartedAt(Instant.now().minusSeconds(60));

        assertThat(service.expirePendingEfiPix(123L)).isFalse();
        assertThat(service.cancelPendingEfiPix(123L, "pix-a")).isTrue();
        assertThat(service.cancelPendingEfiPix(123L, "pix-a")).isFalse();
        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        verify(pix).closePending(123L, "pix-a", "cancelada", false);
    }

    @Test
    void pendingPixCancelPreservesAuthorizationAndRejectsDivergentEnvironmentOrLink() {
        var pix = mock(EfiScheduledPixGateway.class);
        var pending = configurePendingPixForCardCheckout();
        pending.setProviderStatus("authorized");
        assertThat(service.cancelPendingEfiPix(123L, "pix-a")).isFalse();
        verifyNoInteractions(router);

        pending.setProviderStatus("pendente");
        when(router.configured(PaymentProviderType.EFI_PIX)).thenReturn(true);
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(pix);
        when(pix.environment()).thenReturn(PaymentEnvironment.PRODUCTION);
        assertThatThrownBy(() -> service.cancelPendingEfiPix(123L, "pix-a"))
                .isInstanceOf(PaymentGatewayException.class);
        when(pix.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        pending.setProviderSubscriptionId("other");
        assertThatThrownBy(() -> service.cancelPendingEfiPix(123L, "pix-a"))
                .isInstanceOf(PaymentGatewayException.class);
        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verify(pix, never()).closePending(anyLong(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void staleCardQuoteCannotClosePendingPix() {
        var pending = configurePendingPixForCardCheckout();

        assertThatThrownBy(() -> service.payWithEfi(123L, PlanType.PREMIUM, validCardPayer(),
                "12345678901234567890", null, new BigDecimal("18.99"), new BigDecimal("19.99")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("preço ou o cupom mudou");

        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verifyNoInteractions(router);
        verify(efi, never()).createSubscription(any(), anyString(), anyString());
    }

    @Test
    void changedCouponAtReservationCannotClosePendingPix() {
        var pending = configurePendingPixForCardCheckout();
        var discounts = mock(WinbackDiscountService.class);
        var serviceWithDiscounts = new PaymentSubscriptionService(stores, subscriptions, events, router,
                mock(NuvemshopApiClient.class), nuvemshopProperties, mock(MercadoPagoProperties.class), efi,
                paymentNotifications, null, discounts);
        var regular = new BigDecimal("19.99");
        var quoted = new BigDecimal("9.99");
        when(discounts.quote(any(), eq(PlanType.PREMIUM), eq("CUPOM")))
                .thenReturn(new WinbackDiscountService.Quote("CUPOM", quoted, regular));
        when(discounts.reserve(any(), eq(PlanType.PREMIUM), eq("CUPOM"), anyString()))
                .thenReturn(new WinbackDiscountService.Quote("CUPOM", new BigDecimal("12.99"), regular));

        assertThatThrownBy(() -> serviceWithDiscounts.payWithEfi(123L, PlanType.PREMIUM, validCardPayer(),
                "12345678901234567890", "CUPOM", quoted, regular))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("preço ou o cupom mudou");

        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verifyNoInteractions(router);
        verify(efi, never()).createSubscription(any(), anyString(), anyString(), any());
    }

    @Test
    void failedPixRevocationRejectsCardBeforeCreatingItsSubscription() {
        var pending = configurePendingPixForCardCheckout();
        var pix = mock(EfiScheduledPixGateway.class);
        when(router.configured(PaymentProviderType.EFI_PIX)).thenReturn(true);
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(pix);
        when(pix.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        when(pix.closePending(123L, "pix-a", "cancelada", false))
                .thenThrow(new PaymentGatewayException("Efí indisponível"));
        var regular = new BigDecimal("19.99");

        assertThatThrownBy(() -> service.payWithEfi(123L, PlanType.PREMIUM, validCardPayer(),
                "12345678901234567890", null, regular, regular)).isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(PaymentGatewayException.class);

        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verify(efi, never()).createSubscription(any(), anyString(), anyString());
    }

    @Test
    void delayedPixWebhookCannotReconcileReplacementFoundAfterAcquiringStoreLock() {
        var replacement = local();
        replacement.setProvider(PaymentProviderType.EFI_PIX);
        replacement.setProviderSubscriptionId("pix-b");
        replacement.setExternalReference("pix-b");
        replacement.setStatus(PaymentSubscriptionStatus.PENDING);
        when(stores.findByStoreIdForUpdate(123L)).thenReturn(Optional.of(store()));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(replacement));

        service.reconcileEfiPix(123L, "pix-a");

        var order = inOrder(stores, subscriptions);
        order.verify(stores).findByStoreIdForUpdate(123L);
        order.verify(subscriptions).findByStoreId(123L);
        verifyNoInteractions(router);
        verify(subscriptions, never()).save(any());
        assertThat(replacement.getProviderSubscriptionId()).isEqualTo("pix-b");
        assertThat(replacement.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
    }

    @Test
    void currentPixWebhookReconcilesOnlyAfterLockAndReferenceCheck() {
        var pending = local();
        pending.setProvider(PaymentProviderType.EFI_PIX);
        pending.setProviderSubscriptionId("pix-a");
        pending.setExternalReference("pix-a");
        when(stores.findByStoreIdForUpdate(123L)).thenReturn(Optional.of(store()));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(pending));
        when(router.require(PaymentProviderType.EFI_PIX)).thenReturn(gateway);
        when(gateway.getSubscription("pix-a")).thenThrow(new PaymentGatewayException("Efí indisponível"));

        assertThatThrownBy(() -> service.reconcileEfiPix(123L, "pix-a"))
                .isInstanceOf(PaymentGatewayException.class);

        var order = inOrder(stores, subscriptions, gateway);
        order.verify(stores).findByStoreIdForUpdate(123L);
        order.verify(subscriptions).findByStoreId(123L);
        order.verify(gateway).getSubscription("pix-a");
    }

    private PaymentSubscription configurePendingPixForCardCheckout() {
        var merchant = store();
        var pending = local();
        pending.setProvider(PaymentProviderType.EFI_PIX);
        pending.setProviderEnvironment(PaymentEnvironment.SANDBOX);
        pending.setExternalReference("pix-a");
        pending.setProviderSubscriptionId("pix-a");
        pending.setAccessActive(false);
        pending.setStatus(PaymentSubscriptionStatus.PENDING);
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(merchant));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(pending));
        when(efi.configured()).thenReturn(true);
        when(efi.supports(merchant)).thenReturn(true);
        when(efi.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        return pending;
    }

    private static EfiGateway.EfiPayer validCardPayer() {
        return new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com", "11999999999", "1990-01-01");
    }

    @Test
    void repeatedCanceledContractReconciliationPreservesThePaidManualOverride() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        Store store = store();
        store.setPlan(PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);
        when(router.require(PaymentProviderType.EFI)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(new GatewaySubscription(
                "sub-1", "plan-1", "ncf_123_ref", "canceled", "BRL", new BigDecimal("19.99"), null));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);
        service.synchronizeFromSubscription(PaymentProviderType.EFI, "sub-1");
        service.synchronizeFromSubscription(PaymentProviderType.EFI, "sub-1");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(local.isAccessActive()).isFalse();
        assertThat(store.getEffectivePlan()).isEqualTo(PlanType.PREMIUM_PLUS);
        assertThat(store.isCourtesyPremium()).isFalse();
        verify(events, never()).save(any());
    }

    @Test
    void approvedOldContractCannotReplaceTheManuallyChosenPlan() {
        PaymentSubscription local = local();
        Store store = store();
        store.setPlan(PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote());
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("invoice-1", "sub-1", "payment-1", "approved")));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);
        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO, "sub-1");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(store.getEffectivePlan()).isEqualTo(PlanType.PREMIUM_PLUS);
        verify(events, never()).save(any());
    }

    @Test void reactivationUsesThePreviousUltraContractAndRejectsAChangedPlanBeforeCharging() {
        Store store = store(); store.setPlan(PlanType.FREE);
        PaymentSubscription sub = local(); sub.setProvider(PaymentProviderType.EFI);
        sub.setPlan(PlanType.PREMIUM_ULTRA); sub.setStatus(PaymentSubscriptionStatus.ERROR); sub.setAccessActive(false);
        when(stores.findActiveByStoreId(123L)).thenReturn(Optional.of(store));
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(sub));
        when(efi.environment()).thenReturn(br.com.nuvemcustomfields.entity.PaymentEnvironment.PRODUCTION);
        assertThat(service.reactivationPlan(123L)).contains(PlanType.PREMIUM_ULTRA);
        assertThatThrownBy(() -> service.reactivateWithEfi(123L, PlanType.PREMIUM, null, "token", null))
            .hasMessageContaining("plano anterior mudou");
        verify(efi, never()).cancel(anyString());
        sub.setAccessActive(true); sub.setStatus(PaymentSubscriptionStatus.ACTIVE);
        assertThat(service.reactivationPlan(123L)).isEmpty();
    }

    @Test void webhookDowngradeWaitsAnHourAndSuccessfulRenewalCancelsThePendingChange() {
        var local=local();local.setAccessActive(true);local.setStatus(PaymentSubscriptionStatus.ACTIVE);
        var store=store();store.setPlan(PlanType.PREMIUM);
        var paused=new GatewaySubscription("sub-1","plan-1","ncf_123_ref","paused","BRL",new BigDecimal("19.99"),null);
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(paused);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));when(subscriptions.save(local)).thenReturn(local);
        Instant before=Instant.now();service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO,"sub-1");
        Instant deadline=local.getWebhookDowngradeAfter();
        assertThat(deadline).isBetween(before.plusSeconds(3600),Instant.now().plusSeconds(3600));
        assertThat(local.isAccessActive()).isTrue();assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO,"sub-1");
        assertThat(local.getWebhookDowngradeAfter()).isEqualTo(deadline);verify(events,never()).save(any());
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        service.reconcile(123L);
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);assertThat(local.getWebhookDowngradeAfter()).isEqualTo(deadline);
        when(gateway.getSubscription("sub-1")).thenReturn(remote());
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(new GatewayInvoice("invoice-1","sub-1","renewed","approved")));
        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO,"sub-1");
        assertThat(local.getWebhookDowngradeAfter()).isNull();assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(local.isAccessActive()).isTrue();assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);verify(events,never()).save(any());
    }

    @Test void expiredWebhookDelayRechecksAndDowngradesOnlyWhenRenewalHasNotSucceeded() {
        var local=local();local.setAccessActive(true);local.setWebhookDowngradeAfter(Instant.now().minusSeconds(1));
        var store=store();store.setPlan(PlanType.PREMIUM);
        when(subscriptions.findExpiredWebhookDowngrades(any())).thenReturn(java.util.List.of(123L));
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(subscriptions.save(local)).thenReturn(local);when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1","plan-1","ncf_123_ref","paused","BRL",new BigDecimal("19.99"),null));
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        service.expireWebhookDowngrades();
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);assertThat(local.isAccessActive()).isFalse();assertThat(local.getWebhookDowngradeAfter()).isNull();
        verify(events).save(any(PlanEvent.class));
    }

    @Test void expiryRecheckKeepsThePlanWhenTheProviderConfirmsPayment() {
        var local=local();local.setAccessActive(true);local.setWebhookDowngradeAfter(Instant.now().minusSeconds(1));
        var store=store();store.setPlan(PlanType.PREMIUM);
        when(subscriptions.findExpiredWebhookDowngrades(any())).thenReturn(java.util.List.of(123L));
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(subscriptions.save(local)).thenReturn(local);when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote());
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(new GatewayInvoice("invoice-1","sub-1","renewed","approved")));
        service.expireWebhookDowngrades();
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);assertThat(local.isAccessActive()).isTrue();assertThat(local.getWebhookDowngradeAfter()).isNull();
        verify(events,never()).save(any());
    }

    @Test void expiryWithoutProviderResponseUsesTheLastRecordedStatus() {
        var local=local();local.setStatus(PaymentSubscriptionStatus.ACTIVE);local.setAccessActive(true);
        local.setWebhookDowngradeAfter(Instant.now().minusSeconds(1));local.setWebhookDowngradeStatus(PaymentSubscriptionStatus.PAUSED);
        var store=store();store.setPlan(PlanType.PREMIUM);
        when(subscriptions.findExpiredWebhookDowngrades(any())).thenReturn(java.util.List.of(123L));
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));when(subscriptions.save(local)).thenReturn(local);
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenThrow(new PaymentGatewayException("indisponível"));
        service.expireWebhookDowngrades();
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);assertThat(local.isAccessActive()).isFalse();
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.PAUSED);assertThat(local.getWebhookDowngradeStatus()).isNull();
    }

    @Test
    void activatesPlanOnlyAfterApprovedInvoice() {
        PaymentSubscription local = local();
        Store store = store();
        GatewaySubscription remote = remote();
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("invoice-1", "sub-1", "payment-1", "approved", null, null, "(11) 99999-9999")));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO, "sub-1");

        assertThat(local.getPayerPhone()).isEqualTo("11999999999");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(local.isAccessActive()).isTrue();
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        verify(events).save(any(PlanEvent.class));
        verify(paymentNotifications).enqueue(eq(local), argThat(invoice -> "payment-1".equals(invoice.paymentId())));
    }

    @Test void aFailedRenewalKeepsAccessForOneDayThenExpiresAndCanRecover() {
        var mailQueue=mock(RenewalFailureEmailRepository.class);
        service.setRenewalFailures(new RenewalFailurePolicy(mailQueue));
        var local=local(); local.setProvider(PaymentProviderType.EFI); local.setAccessActive(true);
        local.setStatus(PaymentSubscriptionStatus.ACTIVE);
        var store=store(); store.setPlan(local.getPlan());
        var remote=new GatewaySubscription("sub-1","plan-1","ncf_123_ref","active","BRL",new BigDecimal("19.99"),Instant.now().plusSeconds(86400));
        when(router.require(PaymentProviderType.EFI)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(new GatewayInvoice("charge-2","sub-1","charge-2","unpaid")));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store)); when(subscriptions.save(local)).thenReturn(local);
        service.synchronizeFromSubscription(PaymentProviderType.EFI,"sub-1");
        assertThat(local.isAccessActive()).isTrue(); assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.PAST_DUE);
        local.setGraceUntil(Instant.now().minusSeconds(1));
        service.synchronizeFromSubscription(PaymentProviderType.EFI,"sub-1");
        assertThat(local.isAccessActive()).isFalse(); assertThat(store.getPlan()).isEqualTo(PlanType.FREE);
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ERROR);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(new GatewayInvoice("charge-2","sub-1","charge-2","paid")));
        service.synchronizeFromSubscription(PaymentProviderType.EFI,"sub-1");
        assertThat(local.isAccessActive()).isTrue(); assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(local.getRenewalFailureDetectedAt()).isNull(); assertThat(local.getGraceUntil()).isNull();
        verify(mailQueue,times(1)).save(any(RenewalFailureEmail.class));
    }

    @Test void efiWaitingRenewalKeepsAccessUntilFailureStartsOneDayGrace() {
        var mailQueue = mock(RenewalFailureEmailRepository.class);
        service.setRenewalFailures(new RenewalFailurePolicy(mailQueue));
        var local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setAccessActive(true);
        local.setStatus(PaymentSubscriptionStatus.ACTIVE);
        var store = store();
        store.setPlan(local.getPlan());
        var remote = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref", "active", "BRL",
                new BigDecimal("19.99"), Instant.now().plusSeconds(86400));
        when(router.require(PaymentProviderType.EFI)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(
                Optional.of(new GatewayInvoice("charge-2", "sub-1", "charge-2", "waiting")),
                Optional.of(new GatewayInvoice("charge-2", "sub-1", "charge-2", "unpaid")));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.synchronizeFromSubscription(PaymentProviderType.EFI, "sub-1");
        assertThat(local.isAccessActive()).isTrue();
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(local.getGraceUntil()).isNull();

        service.synchronizeFromSubscription(PaymentProviderType.EFI, "sub-1");
        assertThat(local.isAccessActive()).isTrue();
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.PAST_DUE);
        assertThat(java.time.Duration.between(local.getRenewalFailureDetectedAt(), local.getGraceUntil()))
                .isEqualTo(java.time.Duration.ofDays(1));
        verify(mailQueue).save(any(RenewalFailureEmail.class));
    }

    @Test void anUnconfirmedReplacementCannotKeepPaidAccessBeyondTheOriginalGrace() {
        service.setRenewalFailures(new RenewalFailurePolicy(mock(RenewalFailureEmailRepository.class)));
        var sub=local(); sub.setProvider(PaymentProviderType.EFI); sub.setStatus(PaymentSubscriptionStatus.PENDING);
        sub.setAccessActive(false); sub.startRenewalFailure(Instant.now().minusSeconds(90000),"old-charge");
        var store=store(); store.setPlan(PlanType.PREMIUM);
        when(subscriptions.findExpiredRenewalGraceStoreIds(any(),any())).thenReturn(java.util.List.of(123L));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(sub)); when(subscriptions.save(sub)).thenReturn(sub);
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(router.require(PaymentProviderType.EFI)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1","plan-1","ncf_123_ref","active","BRL",new BigDecimal("19.99"),null));
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        service.expireRenewalGrace();
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE); assertThat(sub.getStatus()).isEqualTo(PaymentSubscriptionStatus.ERROR);
    }

    @Test
    void confirmedPaymentConvertsCourtesyIntoPaidSubscription() {
        PaymentSubscription local = local();
        Store store = store();
        store.setPremiumBonusStartedAt(Instant.now().minusSeconds(26 * 86_400));
        store.setPremiumBonusExpiresAt(Instant.now().plusSeconds(4 * 86_400));
        store.setPremiumBonusPlan(PlanType.PREMIUM);
        store.setCourtesyPremium(true);
        store.setCourtesyPremiumReason("Cortesia comercial");
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote());
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("invoice-1", "sub-1", "payment-1", "approved")));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO, "sub-1");

        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(store.isCourtesyPremium()).isFalse();
        assertThat(store.getPremiumBonusExpiresAt()).isNull();
        assertThat(store.getCourtesyPremiumReason()).isNull();
    }

    @Test
    void activatesEfiPlanOnlyAfterPaidCharge() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        Store store = store();
        GatewaySubscription remote = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), Instant.now().plusSeconds(86400));
        when(router.require(PaymentProviderType.EFI)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("charge-1", "sub-1", "charge-1", "paid")));
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.synchronizeFromSubscription(PaymentProviderType.EFI, "sub-1");

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        verify(events).save(any(PlanEvent.class));
    }

    @Test
    void reconcilesEfiUsingChargeIdSavedFromPaymentWhenHistoryIsEmpty() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        local.setLastPaymentId("12345");
        Store store = store();
        GatewaySubscription remote = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), Instant.now().plusSeconds(86400));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(remote);
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        when(efi.getCharge("sub-1", "12345"))
                .thenReturn(new GatewayInvoice("12345", "sub-1", "12345", "settled"));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.reconcile(123L);

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(local.getLastPaymentStatus()).isEqualTo("settled");
    }

    @Test
    void cancelsQueuedPendingSubscriptionBeforeClearingLocalPendingStatus() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        local.setCancellationPending(true);
        Store store = store();
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(
                new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                        "active", "BRL", new BigDecimal("19.99"), null),
                new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                        "canceled", "BRL", new BigDecimal("19.99"), null));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.reconcile(123L);

        var order = inOrder(efi);
        order.verify(efi).getSubscription("sub-1");
        order.verify(efi).cancel("sub-1");
        order.verify(efi).getSubscription("sub-1");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(local.isCancellationPending()).isFalse();
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);
    }

    @Test
    void cancelingPendingPaymentDoesNotRemoveCourtesyPlan() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        local.setCancellationPending(true);
        Store store = store();
        store.setPlan(PlanType.PREMIUM);
        store.setCourtesyPremium(true);
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(
                new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                        "active", "BRL", new BigDecimal("19.99"), null),
                new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                        "canceled", "BRL", new BigDecimal("19.99"), null));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.reconcile(123L);

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(store.isCourtesyPremium()).isTrue();
        verify(events, never()).save(any(PlanEvent.class));
    }

    @Test
    void queuedCancellationRejectsMismatchedRemoteSubscription() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        local.setCancellationPending(true);
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1", "plan-1", "another-store",
                "active", "BRL", new BigDecimal("19.99"), null));

        assertThatThrownBy(() -> service.reconcile(123L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Referencia externa");
        verify(efi, never()).cancel(anyString());
        assertThat(local.isCancellationPending()).isTrue();
    }

    @Test
    void queuedCancellationStaysPendingUntilRemoteConfirmsCancellation() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        local.setCancellationPending(true);
        GatewaySubscription active = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), null);
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(active);

        assertThatThrownBy(() -> service.reconcile(123L))
                .isInstanceOf(PaymentGatewayException.class)
                .hasMessageContaining("Aguardando a confirmação");
        verify(efi).cancel("sub-1");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(local.isCancellationPending()).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "  Preciso reutilizar os campos em vários produtos.  "})
    void selfServiceCancellationKeepsPaidAccessUntilNextBillingDate(String reason) {
        PaymentSubscription local = local();
        local.setStatus(PaymentSubscriptionStatus.ACTIVE);
        local.setAccessActive(true);
        Instant paidUntil = Instant.now().plusSeconds(86400);
        local.setNextPaymentAt(paidUntil);
        Store store = store();
        store.setPlan(PlanType.PREMIUM);
        GatewaySubscription active = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), paidUntil);
        GatewaySubscription canceled = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "canceled", "BRL", new BigDecimal("19.99"), null);
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(active, active, canceled);
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.cancel(123L, reason);

        assertThat(local.getCancellationReason()).isEqualTo(reason == null || reason.isBlank() ? null : reason.strip());
        verify(gateway).cancel("sub-1");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(local.isAccessActive()).isTrue();
        assertThat(local.getNextPaymentAt()).isEqualTo(paidUntil);
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"0,true", "604799,true", "604800,false", "691200,false", "-1,false"})
    void refundNoticeUsesFirstPaidActivationAndStrictSevenDayWindow(long elapsedSeconds, boolean expected) {
        Instant now = Instant.parse("2026-11-02T12:00:00Z");
        PlanEvent event = new PlanEvent();
        org.springframework.test.util.ReflectionTestUtils.setField(event, "createdAt", now.minusSeconds(elapsedSeconds));
        when(events.findFirstByStoreIdAndToPlanInAndSourceInOrderByCreatedAtAscIdAsc(eq(123L), anyCollection(), anyCollection()))
                .thenReturn(Optional.of(event));
        assertThat(service.shouldShowRefundNotice(123L, now)).isEqualTo(expected);
    }

    @Test
    void refundNoticeDoesNotTreatMissingHistoryAsNewSubscription() {
        assertThat(service.shouldShowRefundNotice(123L, Instant.now())).isFalse();
    }

    @Test
    void invalidCancellationReasonDoesNotContactProvider() {
        assertThatThrownBy(() -> service.cancel(123L, "a".repeat(2001)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(router, gateway);
    }

    @Test
    void canceledPlanExpiresLocallyAfterPaidPeriod() {
        PaymentSubscription local = local();
        local.setStatus(PaymentSubscriptionStatus.CANCELED);
        local.setAccessActive(true);
        local.setNextPaymentAt(Instant.now().minusSeconds(1));
        Store store = store();
        store.setPlan(PlanType.PREMIUM);
        when(subscriptions.findByStatusAndAccessActiveTrueAndNextPaymentAtLessThanEqual(
                eq(PaymentSubscriptionStatus.CANCELED), any(Instant.class))).thenReturn(java.util.List.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));

        service.expireCanceledAccess();

        assertThat(local.isAccessActive()).isFalse();
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);
        verify(events).save(any(PlanEvent.class));
    }

    @Test
    void expiresStaleEfiAttemptOnlyAfterCancelingChargeAndSubscription() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setStatus(PaymentSubscriptionStatus.PENDING);
        local.setPendingStartedAt(Instant.now().minusSeconds(31 * 60));
        Store store = store();
        GatewaySubscription active = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), null);
        GatewaySubscription canceled = new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "canceled", "BRL", new BigDecimal("19.99"), null);
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(subscriptions.save(local)).thenReturn(local);
        when(efi.configured()).thenReturn(true);
        when(efi.getSubscription("sub-1")).thenReturn(active, canceled);
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("charge-1", "sub-1", "charge-1", "waiting")));
        when(efi.getCharge("sub-1", "charge-1")).thenReturn(
                new GatewayInvoice("charge-1", "sub-1", "charge-1", "canceled"));

        assertThat(service.expirePendingEfi(123L)).isTrue();

        var order = inOrder(efi);
        order.verify(efi).cancelCharge("charge-1");
        order.verify(efi).cancel("sub-1");
        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.CANCELED);
        assertThat(local.getLastPaymentStatus()).isEqualTo("canceled");
        assertThat(local.getLastError()).contains("pode tentar novamente");
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);
    }

    @Test
    void staleEfiAttemptActivatesPaidChargeInsteadOfCancelingIt() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setStatus(PaymentSubscriptionStatus.PENDING);
        local.setPendingStartedAt(Instant.now().minusSeconds(31 * 60));
        Store store = store();
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(subscriptions.save(local)).thenReturn(local);
        when(efi.configured()).thenReturn(true);
        when(efi.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), Instant.now().plusSeconds(86400)));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("charge-1", "sub-1", "charge-1", "paid")));

        assertThat(service.expirePendingEfi(123L)).isTrue();

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        verify(efi, never()).cancelCharge(anyString());
        verify(efi, never()).cancel(anyString());
    }

    @Test
    void failedRemoteChargeCancellationKeepsAttemptPending() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setStatus(PaymentSubscriptionStatus.PENDING);
        local.setPendingStartedAt(Instant.now().minusSeconds(31 * 60));
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store()));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(efi.configured()).thenReturn(true);
        when(efi.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), null));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("charge-1", "sub-1", "charge-1", "waiting")));
        doThrow(new PaymentGatewayException("Efí indisponível")).when(efi).cancelCharge("charge-1");

        assertThatThrownBy(() -> service.expirePendingEfi(123L))
                .isInstanceOf(PaymentGatewayException.class);

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verify(efi, never()).cancel(anyString());
    }

    @Test
    void canceledEfiSubscriptionWithWaitingChargeStillBlocksRetry() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setStatus(PaymentSubscriptionStatus.PENDING);
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "canceled", "BRL", new BigDecimal("19.99"), null));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("charge-1", "sub-1", "charge-1", "waiting")));

        assertThat(service.reconcile(123L).getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verify(subscriptions, never()).save(local);
    }

    @Test
    void recentEfiAttemptIsNotCanceled() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setStatus(PaymentSubscriptionStatus.PENDING);
        local.setPendingStartedAt(Instant.now().minusSeconds(5 * 60));
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store()));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));

        assertThat(service.expirePendingEfi(123L)).isFalse();
        verifyNoInteractions(efi);
    }

    @Test
    void marksRejectedFirstEfiChargeAsErrorWithoutActivatingPlan() {
        PaymentSubscription local = local();
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderCheckoutId("plan-1");
        Store store = store();
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(local));
        when(router.require(PaymentProviderType.EFI)).thenReturn(efi);
        when(efi.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref",
                "active", "BRL", new BigDecimal("19.99"), Instant.now().plusSeconds(86400)));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("12345", "sub-1", "12345", "unpaid")));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.reconcile(123L);

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.ERROR);
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);
        verifyNoInteractions(events);
    }

    @Test
    void activatesEfiPlanFromDocumentedPaymentResponse() throws Exception {
        Store store = store();
        store.setStoreName("Loja São José");
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("loja@example.com");
        store.setPremiumBonusExpiresAt(Instant.now().plusSeconds(4 * 86_400));
        store.setPremiumBonusPlan(PlanType.PREMIUM);
        AtomicReference<PaymentSubscription> saved = new AtomicReference<>();
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.saveAndFlush(any(PaymentSubscription.class))).thenAnswer(invocation -> {
            PaymentSubscription subscription = invocation.getArgument(0);
            saved.set(subscription);
            return subscription;
        });
        when(subscriptions.save(any(PaymentSubscription.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(efi.configured()).thenReturn(true);
        when(efi.supports(store)).thenReturn(true);
        when(efi.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        when(efi.planId(PlanType.PREMIUM)).thenReturn("72050");
        when(efi.createSubscription(eq(PlanType.PREMIUM), anyString(), anyString())).thenReturn("sub-1");
        when(efi.pay(eq("sub-1"), any(), eq("12345678901234567890"), eq("Loja São José"))).thenReturn(
                new ObjectMapper().readTree("{\"charge_id\":12345,\"status\":\"waiting\",\"payment\":\"credit_card\"}"));
        when(efi.getSubscription("sub-1")).thenAnswer(invocation ->
                new GatewaySubscription("sub-1", "72050", saved.get().getExternalReference(),
                        "active", "BRL", new BigDecimal("19.99"), Instant.now().plusSeconds(86400)));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.of(
                new GatewayInvoice("12345", "sub-1", "12345", "paid")));

        service.payWithEfi(123L, PlanType.PREMIUM,
                new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com",
                        "11999999999", "1990-01-01"), "12345678901234567890");

        assertThat(saved.get().getPayerPhone()).isEqualTo("+5511999999999");
        assertThat(saved.get().getPayerName()).isEqualTo("Cliente Teste");
        assertThat(saved.get().getPayerEmail()).isEqualTo("cliente@example.com");
        assertThat(saved.get().getStatus()).isEqualTo(PaymentSubscriptionStatus.ACTIVE);
        assertThat(saved.get().getLastPaymentId()).isEqualTo("12345");
        assertThat(store.getPlan()).isEqualTo(PlanType.PREMIUM);
        assertThat(store.isCourtesyPremium()).isFalse();
        verify(events).save(any(PlanEvent.class));
    }

    @Test
    void keepsCheckoutPendingWhenAcceptedPaymentHasNoChargeYet() throws Exception {
        Store store = store();
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("loja@example.com");
        AtomicReference<PaymentSubscription> saved = new AtomicReference<>();
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.saveAndFlush(any(PaymentSubscription.class))).thenAnswer(invocation -> {
            PaymentSubscription subscription = invocation.getArgument(0);
            saved.set(subscription);
            return subscription;
        });
        when(subscriptions.save(any(PaymentSubscription.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(efi.configured()).thenReturn(true);
        when(efi.supports(store)).thenReturn(true);
        when(efi.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        when(efi.planId(PlanType.PREMIUM)).thenReturn("72050");
        when(efi.createSubscription(eq(PlanType.PREMIUM), anyString(), anyString())).thenReturn("sub-1");
        when(efi.pay(eq("sub-1"), any(), eq("12345678901234567890"), nullable(String.class))).thenReturn(
                new ObjectMapper().readTree("{\"subscription_id\":\"sub-1\",\"status\":\"active\"}"));
        when(efi.getSubscription("sub-1")).thenAnswer(invocation ->
                new GatewaySubscription("sub-1", "72050", saved.get().getExternalReference(),
                        "active", "BRL", new BigDecimal("19.99"), Instant.now().plusSeconds(86400)));
        when(efi.getLatestInvoice("sub-1")).thenReturn(Optional.empty());

        service.payWithEfi(123L, PlanType.PREMIUM,
                new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com",
                        "11999999999", "1990-01-01"), "12345678901234567890");

        assertThat(saved.get().getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(saved.get().getLastError()).isNull();
        assertThat(saved.get().getProviderSubscriptionId()).isEqualTo("sub-1");
        verify(efi, times(1)).pay(eq("sub-1"), any(), anyString(), nullable(String.class));
        verifyNoInteractions(events);
    }

    @Test
    void doesNotReportCardFailureWhenReadAfterAcceptedPaymentFails() throws Exception {
        Store store = store();
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("loja@example.com");
        AtomicReference<PaymentSubscription> saved = new AtomicReference<>();
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(subscriptions.saveAndFlush(any(PaymentSubscription.class))).thenAnswer(invocation -> {
            PaymentSubscription subscription = invocation.getArgument(0);
            saved.set(subscription);
            return subscription;
        });
        when(efi.configured()).thenReturn(true);
        when(efi.supports(store)).thenReturn(true);
        when(efi.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        when(efi.planId(PlanType.PREMIUM)).thenReturn("72050");
        when(efi.createSubscription(eq(PlanType.PREMIUM), anyString(), anyString())).thenReturn("sub-1");
        when(efi.pay(eq("sub-1"), any(), eq("12345678901234567890"), nullable(String.class))).thenReturn(
                new ObjectMapper().readTree("{\"subscription_id\":\"sub-1\",\"status\":\"active\",\"charge\":{\"id\":12345,\"status\":\"waiting\"}}"));
        when(efi.getSubscription("sub-1")).thenThrow(new PaymentGatewayException("Consulta temporariamente indisponível"));

        service.payWithEfi(123L, PlanType.PREMIUM,
                new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com",
                        "11999999999", "1990-01-01"), "12345678901234567890");

        assertThat(saved.get().getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(saved.get().getProviderSubscriptionId()).isEqualTo("sub-1");
        assertThat(saved.get().getLastError()).isNull();
        verify(efi, times(1)).pay(eq("sub-1"), any(), anyString(), nullable(String.class));
    }

    @Test
    void sendsPublicEfi3NotificationUrlWhenCreatingSubscription() {
        Store store = store();
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("loja@example.com");
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(efi.configured()).thenReturn(true);
        when(efi.supports(store)).thenReturn(true);
        when(efi.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        when(nuvemshopProperties.appBaseUrl()).thenReturn("https://campos-personalizados.wzhub.pro");
        when(efi.createSubscription(eq(PlanType.PREMIUM), anyString(),
                eq("https://campos-personalizados.wzhub.pro/prod/webhooks/efi3")))
                .thenThrow(new PaymentGatewayException("Efí indisponível"));

        assertThatThrownBy(() -> service.payWithEfi(123L, PlanType.PREMIUM,
                new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com",
                        "11999999999", "1990-01-01"), "12345678901234567890"))
                .isInstanceOf(PaymentGatewayException.class);

        verify(efi).createSubscription(eq(PlanType.PREMIUM), anyString(),
                eq("https://campos-personalizados.wzhub.pro/prod/webhooks/efi3"));
    }

    @Test
    void replacesPendingMercadoPagoCheckoutWhenLegacyGatewayIsDisabled() {
        Store store = store();
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("loja@example.com");
        PaymentSubscription pending = local();
        pending.setProviderSubscriptionId(null);
        pending.setProviderCheckoutId("old-mp-plan");
        pending.setStatus(PaymentSubscriptionStatus.PENDING);
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(pending));
        when(efi.configured()).thenReturn(true);
        when(efi.supports(store)).thenReturn(true);
        when(efi.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        when(nuvemshopProperties.appBaseUrl()).thenReturn("https://app.example.com");
        when(efi.createSubscription(eq(PlanType.PREMIUM), anyString(),
                eq("https://app.example.com/prod/webhooks/efi3")))
                .thenThrow(new PaymentGatewayException("Falha simulada da Efí"));

        assertThatThrownBy(() -> service.payWithEfi(123L, PlanType.PREMIUM,
                new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com",
                        "11999999999", "1990-01-01"), "12345678901234567890"))
                .isInstanceOf(PaymentGatewayException.class)
                .hasMessage("Falha simulada da Efí");

        assertThat(pending.getProvider()).isEqualTo(PaymentProviderType.EFI);
        assertThat(pending.getProviderCheckoutId()).isNull();
        verify(router, never()).require(PaymentProviderType.MERCADO_PAGO);
        verify(efi).createSubscription(eq(PlanType.PREMIUM), anyString(), anyString());
    }

    @Test
    void blocksMigrationWhenPendingMercadoPagoSubscriptionCannotBeChecked() {
        Store store = store();
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("loja@example.com");
        PaymentSubscription pending = local();
        pending.setStatus(PaymentSubscriptionStatus.PENDING);
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(pending));
        when(efi.configured()).thenReturn(true);
        when(efi.supports(store)).thenReturn(true);

        assertThatThrownBy(() -> service.payWithEfi(123L, PlanType.PREMIUM,
                new EfiGateway.EfiPayer("Cliente Teste", "12345678901", "cliente@example.com",
                        "11999999999", "1990-01-01"), "12345678901234567890"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("assinatura pendente no provedor anterior");

        verify(efi, never()).createSubscription(any(), anyString(), anyString());
    }

    @Test
    void keepsFreePlanWhileFirstPaymentIsPending() {
        PaymentSubscription local = local();
        Store store = store();
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote());
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO, "sub-1");

        assertThat(local.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        assertThat(local.isAccessActive()).isFalse();
        assertThat(store.getPlan()).isEqualTo(PlanType.FREE);
        verifyNoInteractions(events);
    }

    @Test
    void replacesLegacyPendingSubscriptionWithCheckoutPlanWithoutPayerEmail() {
        Store store = store();
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        store.setStoreEmail("nuvemshop@example.com");
        PaymentSubscription pending = local();
        pending.setStatus(PaymentSubscriptionStatus.PENDING);
        pending.setCheckoutUrl("https://mp.test/old");
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store));
        when(router.requireForStore(store)).thenReturn(gateway);
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(pending));
        when(gateway.provider()).thenReturn(PaymentProviderType.MERCADO_PAGO);
        when(gateway.amount(PlanType.PREMIUM)).thenReturn(new BigDecimal("19.99"));
        when(nuvemshopProperties.appBaseUrl()).thenReturn("https://app.test");
        when(gateway.createCheckout(eq(store), eq(PlanType.PREMIUM), anyString(),
                eq("https://app.test/admin/billing/return")))
                .thenReturn(new GatewayCheckout(null, "plan-2", "https://mp.test/new", "active"));

        String checkoutUrl = service.startCheckout(123L, PlanType.PREMIUM);

        assertThat(checkoutUrl).isEqualTo("https://mp.test/new");
        assertThat(pending.getPayerEmail()).isNull();
        assertThat(pending.getProviderSubscriptionId()).isNull();
        assertThat(pending.getProviderCheckoutId()).isEqualTo("plan-2");
        verify(gateway).cancel("sub-1");
    }

    @Test
    void associatesWebhookSubscriptionByCheckoutPlanId() {
        PaymentSubscription local = local();
        local.setProviderSubscriptionId(null);
        local.setProviderCheckoutId("plan-1");
        Store store = store();
        GatewaySubscription remote = remote();
        when(router.require(PaymentProviderType.MERCADO_PAGO)).thenReturn(gateway);
        when(gateway.getSubscription("sub-1")).thenReturn(remote);
        when(gateway.getLatestInvoice("sub-1")).thenReturn(Optional.empty());
        when(subscriptions.findByProviderSubscriptionId("sub-1")).thenReturn(Optional.empty());
        when(subscriptions.findByProviderCheckoutId("plan-1")).thenReturn(Optional.of(local));
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        when(subscriptions.save(local)).thenReturn(local);

        service.synchronizeFromSubscription(PaymentProviderType.MERCADO_PAGO, "sub-1");

        assertThat(local.getProviderSubscriptionId()).isEqualTo("sub-1");
        assertThat(local.getProviderCheckoutId()).isEqualTo("plan-1");
    }

    @Test
    void overdueCheckoutUsesTheOriginalGatewayOnlyAfterVerifyingCustomerOwnership() {
        var sub = local();
        sub.setProvider(PaymentProviderType.CREEM);
        sub.setProviderEnvironment(PaymentEnvironment.PRODUCTION);
        sub.setProviderPriceId("prod_1");
        sub.setProviderCustomerId("cust_1");
        sub.setStatus(PaymentSubscriptionStatus.PAST_DUE);
        when(stores.findActiveByStoreIdForUpdate(123L)).thenReturn(Optional.of(store()));
        when(subscriptions.findByStoreId(123L)).thenReturn(Optional.of(sub));
        when(router.require(PaymentProviderType.CREEM)).thenReturn(gateway);
        when(gateway.environment()).thenReturn(PaymentEnvironment.PRODUCTION);
        when(gateway.getSubscription("sub-1")).thenReturn(new GatewaySubscription("sub-1", null,
                "ncf_123_ref", "past_due", "BRL", new BigDecimal("19.99"), null, "cust_1", "prod_1", null, null, null));
        when(nuvemshopProperties.appBaseUrl()).thenReturn("https://app.test");
        when(gateway.paymentMethodPortal("cust_1", "https://app.test/admin/billing/return")).thenReturn("https://creem.io/portal");
        assertThat(service.startCheckout(123L, PlanType.PREMIUM)).isEqualTo("https://creem.io/portal");
        sub.setProviderCustomerId("cust_other");
        assertThatThrownBy(() -> service.paymentMethodPortal(123L)).isInstanceOf(PaymentGatewayException.class);
        verify(gateway, times(1)).paymentMethodPortal(anyString(), anyString());
        verify(gateway, never()).createCheckout(any(), any(), any(), any());
    }

    private PaymentSubscription local() {
        PaymentSubscription value = new PaymentSubscription();
        value.setStoreId(123L);
        value.setProvider(PaymentProviderType.MERCADO_PAGO);
        value.setProviderSubscriptionId("sub-1");
        value.setExternalReference("ncf_123_ref");
        value.setPlan(PlanType.PREMIUM);
        value.setCurrency("BRL");
        value.setAmountValue(new BigDecimal("19.99"));
        return value;
    }

    private Store store() {
        Store value = new Store();
        value.setStoreId(123L);
        value.setPlan(PlanType.FREE);
        return value;
    }

    private GatewaySubscription remote() {
        return new GatewaySubscription("sub-1", "plan-1", "ncf_123_ref", "authorized", "BRL",
                new BigDecimal("19.99"), Instant.now().plusSeconds(86400));
    }

}
