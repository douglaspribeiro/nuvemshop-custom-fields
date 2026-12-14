package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.payment.EfiRecurringPixClient;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.payment.PaymentGatewayException;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import br.com.nuvemcustomfields.service.WinbackDiscountService;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class EfiPixCheckoutControllerTest {
    private static final long STORE_ID = 91771L;
    private static final BigDecimal AMOUNT = new BigDecimal("19.99");
    private static final String CPF = "12345678901";
    private static final URI BANK_REDIRECT = URI.create("https://bank.example/consent");
    private final Store store = new Store();
    private final StoreRepository stores = mock(StoreRepository.class);
    private final AdminStoreService admin = mock(AdminStoreService.class);
    private final PaymentSubscriptionRepository subscriptions = mock(PaymentSubscriptionRepository.class);
    private final EfiScheduledPixGateway gateway = mock(EfiScheduledPixGateway.class);
    private final EfiRecurringPixClient client = mock(EfiRecurringPixClient.class);
    private final PaymentSubscriptionService billing = mock(PaymentSubscriptionService.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final Messages messages = mock(Messages.class);
    private final UUID bank = UUID.randomUUID();
    private final EfiPixCheckoutController controller = new EfiPixCheckoutController(stores, admin, subscriptions,
            gateway, client, new FeatureAccessProperties(STORE_ID + ":scheduled-pix"), billing, tx, db, messages);

    @BeforeEach
    void configureCheckout() {
        store.setStoreId(STORE_ID);
        store.setStoreCountryCode("BR");
        when(admin.requireCurrentStore(any())).thenReturn(store);
        when(gateway.configured()).thenReturn(true);
        when(gateway.supports(store)).thenReturn(true);
        when(billing.provider(store)).thenReturn(Optional.of(PaymentProviderType.EFI));
        when(billing.planAvailable(store, PlanType.PREMIUM)).thenReturn(true);
        when(billing.efiQuote(store, PlanType.PREMIUM)).thenReturn(new WinbackDiscountService.Quote(null, AMOUNT, AMOUNT));
    }

    @Test
    void staleSessionLeavesNewerPendingAttemptUntouched() {
        var oldSession = checkoutSession(UUID.randomUUID());
        var currentAttempt = UUID.randomUUID();
        var pending = pending(currentAttempt);
        when(subscriptions.findByStoreId(STORE_ID)).thenReturn(Optional.of(pending));
        var flash = new RedirectAttributesModelMap();

        assertThat(submit(oldSession, flash)).isEqualTo("redirect:/admin/billing");

        assertThat(flash.getFlashAttributes()).containsKey("error");
        assertThat(pending.getExternalReference()).isEqualTo(currentAttempt.toString());
        assertThat(pending.getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verify(billing, never()).cancelPendingEfiPix(anyLong(), anyString());
        verifyNoInteractions(client, db, tx);
    }

    @Test
    void rechecksUnderStoreLockWhenOtherSessionReservesAfterInitialRead() throws Exception {
        var attemptA = UUID.randomUUID();
        var attemptB = UUID.randomUUID();
        var sessionA = checkoutSession(attemptA);
        var sessionB = checkoutSession(attemptB);
        var current = new AtomicReference<PaymentSubscription>();
        var transactions = new AtomicInteger();
        var beforeLock = new CountDownLatch(1);
        var continueA = new CountDownLatch(1);
        when(subscriptions.findByStoreId(STORE_ID)).thenAnswer(call -> Optional.ofNullable(current.get()));
        when(subscriptions.saveAndFlush(any())).thenAnswer(call -> {
            PaymentSubscription saved = call.getArgument(0);
            current.set(saved);
            return saved;
        });
        when(stores.findActiveByStoreIdForUpdate(STORE_ID)).thenReturn(Optional.of(store));
        when(tx.execute(any())).thenAnswer(call -> {
            if (transactions.getAndIncrement() == 0) {
                beforeLock.countDown();
                assertThat(continueA.await(5, TimeUnit.SECONDS)).isTrue();
            }
            TransactionCallback<?> callback = call.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
        when(gateway.provider()).thenReturn(PaymentProviderType.EFI_PIX);
        when(gateway.environment()).thenReturn(PaymentEnvironment.SANDBOX);
        when(client.start(eq(STORE_ID), eq(attemptB), eq(CPF), eq(bank.toString()), eq(AMOUNT), any()))
                .thenReturn(new EfiRecurringPixClient.Consent("urn:efi:session-b", BANK_REDIRECT));
        var flashA = new RedirectAttributesModelMap();

        try (var executor = Executors.newSingleThreadExecutor()) {
            var responseA = executor.submit(() -> submit(sessionA, flashA));
            try {
                assertThat(beforeLock.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(submit(sessionB, new RedirectAttributesModelMap())).isEqualTo("redirect:" + BANK_REDIRECT);
            } finally {
                continueA.countDown();
            }
            assertThat(responseA.get(5, TimeUnit.SECONDS)).isEqualTo("redirect:/admin/billing");
        }

        assertThat(flashA.getFlashAttributes()).containsKey("error");
        assertThat(current.get().getExternalReference()).isEqualTo(attemptB.toString());
        assertThat(current.get().getStatus()).isEqualTo(PaymentSubscriptionStatus.PENDING);
        verify(stores, times(2)).findActiveByStoreIdForUpdate(STORE_ID);
        verify(subscriptions).saveAndFlush(current.get());
        verify(billing, never()).cancelPendingEfiPix(anyLong(), anyString());
        verify(client).start(eq(STORE_ID), eq(attemptB), eq(CPF), eq(bank.toString()), eq(AMOUNT), any());
        verifyNoMoreInteractions(client);
    }

    @Test
    void usesSessionAttemptWhenClosingAnObservedPendingAttemptBeforeReplacement() {
        var attempt = UUID.randomUUID();
        var session = checkoutSession(attempt);
        var previous = pending(attempt);
        previous.setPlan(PlanType.PREMIUM_PLUS);
        when(subscriptions.findByStoreId(STORE_ID)).thenReturn(Optional.of(previous));
        var flash = new RedirectAttributesModelMap();

        assertThat(submit(session, flash)).isEqualTo("redirect:/admin/billing");

        verify(billing).cancelPendingEfiPix(STORE_ID, attempt.toString());
        assertThat(flash.getFlashAttributes()).containsKey("error");
        verifyNoInteractions(client, db, tx);
    }

    @Test
    void cannotReserveTheSameReferenceAfterTheAttemptWasCanceled() {
        var attempt = UUID.randomUUID();
        var previous = pending(attempt);
        previous.setStatus(PaymentSubscriptionStatus.CANCELED);
        when(subscriptions.findByStoreId(STORE_ID)).thenReturn(Optional.of(previous));
        when(stores.findActiveByStoreIdForUpdate(STORE_ID)).thenReturn(Optional.of(store));
        when(tx.execute(any())).thenAnswer(call -> {
            TransactionCallback<?> callback = call.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
        var flash = new RedirectAttributesModelMap();

        assertThat(submit(checkoutSession(attempt), flash)).isEqualTo("redirect:/admin/billing");

        assertThat(flash.getFlashAttributes()).containsKey("error");
        verifyNoInteractions(client, db);
        verify(subscriptions, never()).saveAndFlush(any());
    }

    @Test
    void staleCsrfCannotBeUsedForARefreshedFormInTheSameSession() {
        var session = checkoutSession(UUID.randomUUID());
        var oldCsrf = checkoutForm(session).csrf();
        session.setAttribute(EfiPixCheckoutController.CHECKOUT_FORM, checkoutForm(checkoutSession(UUID.randomUUID())));
        var flash = new RedirectAttributesModelMap();

        assertThatThrownBy(() -> controller.submit(PlanType.PREMIUM, oldCsrf, bank, CPF, AMOUNT, session, flash))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> controller.cancelPending(oldCsrf, session, flash))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(billing, subscriptions, client, db, tx);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"AR", "MX", "CL", "CO", " "})
    void blocksNewPixButAllowsCancellationOfExistingAttemptWithoutCheckout(String country) {
        store.setStoreCountryCode(country);
        var attempt = UUID.randomUUID();
        var formSession = checkoutSession(attempt);
        var freshSession = new MockHttpSession();
        var token = EfiPixCheckoutController.prepareCancellation(freshSession, STORE_ID, pending(attempt));
        var flash = new RedirectAttributesModelMap();
        when(billing.cancelPendingEfiPix(STORE_ID, attempt.toString())).thenReturn(true);
        when(messages.get("admin.billing.pix.cancel.success")).thenReturn("cancelled");

        assertForbidden(() -> controller.form(PlanType.PREMIUM, freshSession, new ExtendedModelMap(), flash));
        assertForbidden(() -> submit(formSession, flash));
        assertForbidden(() -> controller.submit(PlanType.PREMIUM, token, bank, CPF, AMOUNT, freshSession, flash));
        assertThat(controller.cancelPending(token, freshSession, flash)).isEqualTo("redirect:/admin/billing");
        assertThat(flash.getFlashAttributes().get("message")).isEqualTo("cancelled");
        assertForbidden(() -> controller.cancelPending(token, freshSession, flash));
        verify(billing).cancelPendingEfiPix(STORE_ID, attempt.toString());
        verifyNoMoreInteractions(billing);
        verifyNoInteractions(client, db, subscriptions, tx);
    }

    @ParameterizedTest
    @CsvSource({"false,true", "true,false", "true,true"})
    void brazilStoreCanOpenCheckoutWhenGranted(boolean global, boolean grant) {
        var eligible = new EfiPixCheckoutController(stores, admin, subscriptions, gateway, client,
                new FeatureAccessProperties(grant ? STORE_ID + ":scheduled-pix" : "", global),
                billing, tx, db, messages);
        var session = new MockHttpSession();
        var model = new ExtendedModelMap();
        var participants = JsonNodeFactory.instance.objectNode();
        participants.putArray("participantes");
        when(client.participants()).thenReturn(participants);

        assertThat(eligible.form(PlanType.PREMIUM, session, model, new RedirectAttributesModelMap()))
                .isEqualTo("admin/efi-pix");
        assertThat(model.get("token")).isEqualTo(checkoutForm(session).csrf());
        verify(client).participants();
        verifyNoInteractions(db, tx);
    }

    @Test
    void rejectsCancellationTokenFromAnotherStoreSessionOrExpiredForm() {
        var attempt = UUID.randomUUID();
        var session = new MockHttpSession();
        var token = EfiPixCheckoutController.prepareCancellation(session, STORE_ID, pending(attempt));
        var flash = new RedirectAttributesModelMap();
        assertForbidden(() -> controller.cancelPending(token, new MockHttpSession(), flash));
        store.setStoreId(STORE_ID + 1);
        assertForbidden(() -> controller.cancelPending(token, session, flash));
        store.setStoreId(STORE_ID);
        var replaced = EfiPixCheckoutController.prepareCancellation(session, STORE_ID, pending(attempt));
        assertForbidden(() -> controller.cancelPending(token, session, flash));
        session.setAttribute(EfiPixCheckoutController.CANCEL_FORM,
                new EfiPixCheckoutController.CancelForm(STORE_ID, replaced, attempt.toString(), Instant.EPOCH));
        assertForbidden(() -> controller.cancelPending(replaced, session, flash));
        verifyNoInteractions(billing, subscriptions, client, db, tx);
    }

    @Test
    void cancellationTokenNeverOpensPurchaseAndStillWorksAfterRemovingBrazilStoreGrant() {
        var attempt = UUID.randomUUID();
        var session = new MockHttpSession();
        var token = EfiPixCheckoutController.prepareCancellation(session, STORE_ID, pending(attempt));
        var purchaseSession = checkoutSession(attempt);
        var flash = new RedirectAttributesModelMap();
        var restricted = new EfiPixCheckoutController(stores, admin, subscriptions, gateway, client,
                new FeatureAccessProperties(""), billing, tx, db, messages);
        when(billing.cancelPendingEfiPix(STORE_ID, attempt.toString())).thenReturn(true);
        when(messages.get("admin.billing.pix.cancel.success")).thenReturn("cancelled");

        assertForbidden(() -> controller.submit(PlanType.PREMIUM, token, bank, CPF, AMOUNT, session, flash));
        assertForbidden(() -> restricted.form(PlanType.PREMIUM, session, new ExtendedModelMap(), flash));
        assertForbidden(() -> restricted.submit(PlanType.PREMIUM, checkoutForm(purchaseSession).csrf(),
                bank, CPF, AMOUNT, purchaseSession, flash));
        assertThat(restricted.cancelPending(token, session, flash)).isEqualTo("redirect:/admin/billing");
        verify(billing).cancelPendingEfiPix(STORE_ID, attempt.toString());
        verifyNoMoreInteractions(billing);
        verifyNoInteractions(client, db, subscriptions, tx);
    }

    @Test
    void consumesTokenOnUnconfirmedCancellationAndCanIssueAnotherForPendingAttempt() {
        var attempt = UUID.randomUUID();
        var session = new MockHttpSession();
        var subscription = pending(attempt);
        var token = EfiPixCheckoutController.prepareCancellation(session, STORE_ID, subscription);
        var flash = new RedirectAttributesModelMap();
        when(billing.cancelPendingEfiPix(STORE_ID, attempt.toString()))
                .thenThrow(new PaymentGatewayException("Efí indisponível"));
        when(messages.get("admin.billing.pix.cancel.unconfirmed")).thenReturn("unconfirmed");

        assertThat(controller.cancelPending(token, session, flash)).isEqualTo("redirect:/admin/billing");
        assertThat(flash.getFlashAttributes().get("error")).isEqualTo("unconfirmed");
        assertForbidden(() -> controller.cancelPending(token, session, flash));
        assertThat(EfiPixCheckoutController.prepareCancellation(session, STORE_ID, subscription))
                .isNotNull().isNotEqualTo(token);
        subscription.setProviderStatus("authorized");
        assertThat(EfiPixCheckoutController.prepareCancellation(session, STORE_ID, subscription)).isNull();
        assertThat(session.getAttribute(EfiPixCheckoutController.CANCEL_FORM)).isNull();
    }

    private static void assertForbidden(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    private static EfiPixCheckoutController.CheckoutForm checkoutForm(MockHttpSession session) {
        return (EfiPixCheckoutController.CheckoutForm) session.getAttribute(EfiPixCheckoutController.CHECKOUT_FORM);
    }

    private MockHttpSession checkoutSession(UUID attempt) {
        var session = new MockHttpSession();
        session.setAttribute(EfiPixCheckoutController.CHECKOUT_FORM,
                new EfiPixCheckoutController.CheckoutForm(STORE_ID, UUID.randomUUID(), attempt));
        return session;
    }

    private String submit(MockHttpSession session, RedirectAttributesModelMap flash) {
        return controller.submit(PlanType.PREMIUM, checkoutForm(session).csrf(), bank,
                CPF, AMOUNT, session, flash);
    }

    private static PaymentSubscription pending(UUID attempt) {
        var subscription = new PaymentSubscription();
        subscription.setStoreId(STORE_ID);
        subscription.setExternalReference(attempt.toString());
        subscription.setProvider(PaymentProviderType.EFI_PIX);
        subscription.setStatus(PaymentSubscriptionStatus.PENDING);
        subscription.setPlan(PlanType.PREMIUM);
        return subscription;
    }
}
