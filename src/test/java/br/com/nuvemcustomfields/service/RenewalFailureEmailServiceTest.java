package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.properties.SesProperties;
import br.com.nuvemcustomfields.repository.*;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mail.javamail.JavaMailSender;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RenewalFailureEmailServiceTest {
    final StoreRepository stores = mock(StoreRepository.class);
    final PaymentSubscriptionRepository subscriptions = mock(PaymentSubscriptionRepository.class);
    final PlanEventRepository events = mock(PlanEventRepository.class);
    final PaymentNotificationOutboxRepository history = mock(PaymentNotificationOutboxRepository.class);
    final StoreAdminEmailService emails = mock(StoreAdminEmailService.class);
    final RenewalFailureEmailService service = new RenewalFailureEmailService(stores, subscriptions, events, history, emails, "https://app.example.com");
    Store store; PaymentSubscription sub;

    @BeforeEach void setup() {
        store = new Store(); store.setStoreId(12L); store.setStoreName("Loja");
        store.setStoreEmail("owner@example.com"); store.setStoreCountryCode("BR"); store.setPlan(PlanType.FREE);
        sub = new PaymentSubscription(); sub.setStoreId(12L); sub.setProvider(PaymentProviderType.EFI);
        sub.setPlan(PlanType.PREMIUM_ULTRA);
        sub.setProviderSubscriptionId("contract"); sub.setLastPaymentId("charge");
        sub.setStatus(PaymentSubscriptionStatus.ERROR); sub.setLastPaymentStatus("unpaid");
        when(stores.findByStoreId(12L)).thenReturn(Optional.of(store));
        when(subscriptions.findByStoreId(12L)).thenReturn(Optional.of(sub));
        when(history.existsByStoreId(12L)).thenReturn(true);
    }

    @Test void previewsAndSendsTheEfiRecoveryInstructions() {
        var notice = service.preview(12L);
        assertThat(notice.eligible()).isTrue();
        assertThat(notice.body()).contains("plano gratuito (FREE)", "reativar seu plano Ultra", "mesmo plano", "após a confirmação");
        assertThat(notice.body()).contains("Suas configurações continuam salvas", "não precisa cadastrar tudo novamente")
            .doesNotContain("3 dias", "três dias");
        assertThat(notice.actionLabel()).isEqualTo("Reativar meu plano Ultra");
        assertThat(notice.actionUrl()).isEqualTo("https://app.example.com/admin/billing/reactivate?storeId=12");
        service.send(12L, notice.fingerprint());
        verify(emails).sendAction(12L, notice.subject(), notice.body(), notice.actionLabel(), notice.actionUrl(), "MANUAL", null);
    }

    @Test void neverEmailsRawProviderErrorsOrGuessesADeclineReason() {
        sub.setTechnicalError("secret token and card data"); sub.setLastError("HTTP 401 secret credential");
        assertThat(service.preview(12L).body()).contains("sem um motivo específico")
            .doesNotContain("secret", "401", "credential");
        sub.setLastError("insufficient_funds");
        assertThat(service.preview(12L).body()).contains("saldo ou limite insuficiente");
    }

    @Test void blocksIfPaymentHasRecoveredSinceThePageWasOpened() {
        var notice = service.preview(12L);
        sub.setAccessActive(true); store.setPlan(PlanType.PREMIUM_ULTRA);
        assertThatThrownBy(() -> service.send(12L, notice.fingerprint())).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(emails);
    }

    @Test void requiresPriorPaidHistoryAndARealFailedCharge() {
        when(history.existsByStoreId(12L)).thenReturn(false);
        assertThat(service.preview(12L).eligible()).isFalse();
        when(history.existsByStoreId(12L)).thenReturn(true);
        sub.setLastPaymentStatus("paid");
        assertThat(service.preview(12L).eligible()).isFalse();
    }

    @Test void excludesSandboxCourtesyAndUninstalledStores() {
        sub.setProviderEnvironment(PaymentEnvironment.SANDBOX);
        assertThat(service.preview(12L).eligible()).isFalse();
        sub.setProviderEnvironment(PaymentEnvironment.PRODUCTION); store.setCourtesyPremium(true);
        assertThat(service.preview(12L).eligible()).isFalse();
        store.setCourtesyPremium(false); store.setUninstalledAt(java.time.Instant.now());
        assertThat(service.preview(12L).eligible()).isFalse();
    }

    @Test void manualOverrideSuppressesAnAlreadyQueuedRenewalFailureNotice() {
        var notice = service.preview(12L);
        store.setPlan(PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);
        assertThat(service.preview(12L).eligible()).isFalse();
        assertThatThrownBy(() -> service.send(12L, notice.fingerprint())).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(emails);
    }

    @Test void rejectsAChangedChargeOrRecipientInsteadOfSendingAnOutdatedNotice() {
        var notice = service.preview(12L);
        sub.setLastPaymentId("new-charge");
        assertThatThrownBy(() -> service.send(12L, notice.fingerprint())).hasMessageContaining("mudou");
        verifyNoInteractions(emails);
    }

    @Test void generatesSpanishForSpanishSpeakingStores() {
        store.setStoreCountryCode("MX");
        assertThat(service.preview(12L).body()).contains("plan gratuito", "reactivar tu plan Ultra");
    }

    @Test void excludesPendingUpgradesInsteadOfCallingThemRenewalFailures() {
        sub.setUpgradePaymentPending(true);
        assertThat(service.preview(12L).eligible()).isFalse();
        assertThat(service.preview(12L).unavailableReason()).contains("upgrade pendente");
    }

    @Test void theGraceEmailStatesTheRealDeadlineAndKeepsConfigurationsSaved() {
        store.setPlan(PlanType.PREMIUM_ULTRA); sub.setAccessActive(true);
        sub.setStatus(PaymentSubscriptionStatus.PAST_DUE); sub.startRenewalFailure(java.time.Instant.now(), "charge");
        var notice=service.preview(12L);
        assertThat(notice.eligible()).isTrue();
        assertThat(notice.body()).contains("24 horas", "Regularize o pagamento até", "configurações continuam salvas")
            .doesNotContain("3 dias", "Sua assinatura voltou");
    }

    @Test void manualSendAllowsAnotherEmailAfterAutomaticDelivery() {
        var queue = mock(RenewalFailureEmailRepository.class);
        service.setAutomaticEmails(queue);
        sub.startRenewalFailure(java.time.Instant.now().minusSeconds(100000), "charge");
        var automatic = new RenewalFailureEmail();
        automatic.setStoreId(12L);
        automatic.setProvider(PaymentProviderType.EFI);
        automatic.setSubscriptionId("contract");
        automatic.setPaymentId("charge");
        automatic.finish(RenewalFailureEmail.State.SENT);
        when(queue.findFirstByStoreIdOrderByIdDesc(12L)).thenReturn(Optional.of(automatic));
        var guard = mock(EmailDispatchGuardService.class);
        service.setOnceGuard(guard);

        assertThat(service.automaticState(12L)).isEqualTo("SENT");
        var notice = service.preview(12L);
        service.send(12L, notice.fingerprint());

        verify(emails).sendAction(12L, notice.subject(), notice.body(), notice.actionLabel(), notice.actionUrl(), "MANUAL", null);
        verifyNoInteractions(guard);
        verify(queue).findFirstByStoreIdOrderByIdDesc(12L);
        verifyNoMoreInteractions(queue);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retriesAutomaticNoticeAfterRecoverableValidationBeforeTransport(boolean missingConfiguration) {
        var guard = mock(EmailDispatchGuardService.class);
        var properties = mock(SesProperties.class);
        var sender = mock(JavaMailSender.class);
        var mail = MailTestSupport.message();
        var adminEmails = new StoreAdminEmailService(stores, properties, sender, StoreAdminEmailServiceTest.templates());
        var automaticService = new RenewalFailureEmailService(stores, subscriptions, events, history,
                adminEmails, "https://app.example.com");
        automaticService.setOnceGuard(guard);
        String source = "renewal:EFI:contract:charge";
        when(guard.tryReserve(12L, "RENEWAL_FAILURE", source)).thenReturn(true, false);
        when(sender.createMimeMessage()).thenReturn(mail);
        when(properties.from()).thenReturn("support@example.com");
        when(properties.configured()).thenReturn(!missingConfiguration);
        if (!missingConfiguration) {
            store.setStoreEmail("invalid");
        }

        var notice = automaticService.preview(12L);
        assertThatThrownBy(() -> automaticService.sendAutomatic(12L, notice.fingerprint()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(missingConfiguration ? "não está configurado" : "e-mail válido");
        verifyNoInteractions(guard, sender);

        store.setStoreEmail("owner@example.com");
        when(properties.configured()).thenReturn(true);
        var corrected = automaticService.preview(12L);
        automaticService.sendAutomatic(12L, corrected.fingerprint());
        var order = inOrder(sender, guard);
        order.verify(sender).createMimeMessage();
        order.verify(guard).tryReserve(12L, "RENEWAL_FAILURE", source);
        order.verify(sender).send(mail);

        assertThatThrownBy(() -> automaticService.sendAutomatic(12L, corrected.fingerprint()))
                .isInstanceOf(EmailDispatchGuardService.DuplicateEmailDispatchException.class);
        verify(sender).send(mail);
    }

    @Test void creemNoticeUsesRecordedOverdueIncidentWithoutRelabelingThePaidCharge() {
        sub.setProvider(PaymentProviderType.CREEM);sub.setProviderStatus("past_due");sub.setLastPaymentStatus("paid");
        sub.setStatus(PaymentSubscriptionStatus.PAST_DUE);sub.startRenewalFailure(java.time.Instant.now(),"creem-overdue:incident");
        sub.setAccessActive(true);store.setPlan(PlanType.PREMIUM_ULTRA);
        var notice=service.preview(12L);assertThat(notice.eligible()).isTrue();
        assertThat(notice.body()).contains("falha na renovação","24 horas").doesNotContain("saldo ou limite insuficiente");
        service.sendAutomatic(12L, notice.fingerprint());
        verify(emails).sendAction(eq(12L), eq(notice.subject()), eq(notice.body()), eq(notice.actionLabel()),
                eq(notice.actionUrl()), eq("RENEWAL_FAILURE"), eq("renewal:CREEM:contract:creem-overdue:incident"), any());
        sub.setStatus(PaymentSubscriptionStatus.CANCELED);sub.setProviderStatus("canceled");
        sub.setAccessActive(false);store.setPlan(PlanType.FREE);
        assertThat(service.preview(12L).eligible()).isFalse();
    }
    @Test void creemStatusOnlyNoticeIsTranslatedAndRecoveredPaymentsAreNotNotified() {
        sub.setProvider(PaymentProviderType.CREEM);sub.setProviderStatus("unpaid");sub.setLastPaymentStatus("paid");
        sub.setStatus(PaymentSubscriptionStatus.PAST_DUE);sub.startRenewalFailure(java.time.Instant.now(),"creem-overdue:incident");
        sub.setAccessActive(true);store.setPlan(PlanType.PREMIUM_ULTRA);store.setStoreCountryCode("AR");
        assertThat(service.preview(12L).eligible()).isTrue();assertThat(service.preview(12L).body()).contains("falla en la renovación");
        var notice=service.preview(12L);sub.clearRenewalFailure();sub.setStatus(PaymentSubscriptionStatus.ACTIVE);sub.setProviderStatus("active");
        assertThatThrownBy(()->service.send(12L,notice.fingerprint())).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(emails);
    }
}
