package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentAttempt;
import br.com.nuvemcustomfields.entity.PaymentAttemptStatus;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.PlanEvent;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.payment.GatewayCheckout;
import br.com.nuvemcustomfields.payment.GatewayInvoice;
import br.com.nuvemcustomfields.payment.GatewaySubscription;
import br.com.nuvemcustomfields.payment.EfiGateway;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.payment.PaymentGateway;
import br.com.nuvemcustomfields.payment.PaymentGatewayException;
import br.com.nuvemcustomfields.properties.MercadoPagoProperties;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.PaymentCatalogPriceRepository;
import br.com.nuvemcustomfields.repository.PlanEventRepository;
import br.com.nuvemcustomfields.repository.PaymentAttemptRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentSubscriptionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(PaymentSubscriptionService.class);
    private static final long PENDING_TIMEOUT_MINUTES = 30;
    private static final String EXPIRED_ATTEMPT_MESSAGE =
            "A tentativa anterior não foi confirmada em 30 minutos e foi cancelada. Você pode tentar novamente.";

    private final StoreRepository stores;
    private final PaymentSubscriptionRepository subscriptions;
    private final PlanEventRepository planEvents;
    private final PaymentGatewayRouter router;
    private final NuvemshopApiClient nuvemshopApi;
    private final NuvemshopProperties nuvemshopProperties;
    private final MercadoPagoProperties mercadoPagoProperties;
    private final EfiGateway efi;
    private final PaymentNotificationService paymentNotifications;
    private final PaymentAttemptRepository attempts;
    private final WinbackDiscountService winbackDiscounts;
    private PaymentCatalogPriceRepository catalog;
    @Autowired
    public void setPaymentCatalog(PaymentCatalogPriceRepository catalog) { this.catalog = catalog; }
    private DodoCouponService dodoCoupons;
    @Autowired(required=false)
    public void setDodoCoupons(DodoCouponService service) { dodoCoupons=service; }
    private DodoLiveCheckoutService dodoLiveCheckout;
    @Autowired(required = false)
    public void setDodoLiveCheckout(DodoLiveCheckoutService service) { this.dodoLiveCheckout = service; }
    private DodoTestCheckoutService dodoTestCheckout;
    @Autowired(required = false)
    public void setDodoTestCheckout(DodoTestCheckoutService service) { this.dodoTestCheckout = service; }
    private CreemCheckoutService creemCheckout;
    private StripeCheckoutService stripeCheckout;
    @Autowired(required = false)
    public void setStripeCheckout(StripeCheckoutService service) { this.stripeCheckout = service; }
    private CreemUpgradeService creemUpgrade;
    @Autowired(required = false)
    public void setCreemUpgrade(CreemUpgradeService service) { this.creemUpgrade = service; }

    @Autowired(required = false)
    public void setCreemCheckout(CreemCheckoutService service) { this.creemCheckout = service; }

    @Autowired
    public PaymentSubscriptionService(
            StoreRepository stores,
            PaymentSubscriptionRepository subscriptions,
            PlanEventRepository planEvents,
            PaymentGatewayRouter router,
            NuvemshopApiClient nuvemshopApi,
            NuvemshopProperties nuvemshopProperties,
            MercadoPagoProperties mercadoPagoProperties,
            EfiGateway efi,
            PaymentNotificationService paymentNotifications,
            PaymentAttemptRepository attempts,
            WinbackDiscountService winbackDiscounts
    ) {
        this.stores = stores;
        this.subscriptions = subscriptions;
        this.planEvents = planEvents;
        this.router = router;
        this.nuvemshopApi = nuvemshopApi;
        this.nuvemshopProperties = nuvemshopProperties;
        this.mercadoPagoProperties = mercadoPagoProperties;
        this.efi = efi;
        this.paymentNotifications = paymentNotifications;
        this.attempts = attempts;
        this.winbackDiscounts = winbackDiscounts;
    }

    public PaymentSubscriptionService(StoreRepository stores, PaymentSubscriptionRepository subscriptions,
            PlanEventRepository planEvents, PaymentGatewayRouter router, NuvemshopApiClient nuvemshopApi,
            NuvemshopProperties nuvemshopProperties, MercadoPagoProperties mercadoPagoProperties, EfiGateway efi,
            PaymentNotificationService paymentNotifications, PaymentAttemptRepository attempts) {
        this(stores, subscriptions, planEvents, router, nuvemshopApi, nuvemshopProperties, mercadoPagoProperties,
                efi, paymentNotifications, attempts, null);
    }

    public PaymentSubscriptionService(StoreRepository stores, PaymentSubscriptionRepository subscriptions,
            PlanEventRepository planEvents, PaymentGatewayRouter router, NuvemshopApiClient nuvemshopApi,
            NuvemshopProperties nuvemshopProperties, MercadoPagoProperties mercadoPagoProperties,
            EfiGateway efi, PaymentNotificationService paymentNotifications) {
        this(stores, subscriptions, planEvents, router, nuvemshopApi, nuvemshopProperties,
                mercadoPagoProperties, efi, paymentNotifications, null, null);
    }

    public boolean available(Store store) {
        if (router.forStore(store).isEmpty()
                && store.getStoreCountryCode() != null && store.getStoreCurrency() != null) return false;
        refreshProfileIfNeeded(store);
        return router.forStore(store).isPresent();
    }

    public boolean mercadoPagoEnabled() {
        return router.configured(PaymentProviderType.MERCADO_PAGO);
    }

    public boolean anyGatewayEnabled() { return efiEnabled() || mercadoPagoEnabled() || router.configured(PaymentProviderType.CREEM) || router.configured(PaymentProviderType.DODO_TEST) || router.configured(PaymentProviderType.DODO) || router.configured(PaymentProviderType.STRIPE); }
    public Optional<PaymentProviderType> provider(Store store) {
        return router.forStore(store).map(PaymentGateway::provider);
    }

    public boolean efiEnabled() { return efi.configured(); }
    public String efiPayeeCode() { return efi.payeeCode(); }
    public boolean efiSandbox() { return efi.sandbox(); }
    private RenewalFailurePolicy renewalFailures;
    @Autowired
    void setRenewalFailures(RenewalFailurePolicy policy) { this.renewalFailures = policy; }

    /** The plan comes from the failed contract, never from a recovery URL. */
    public Optional<PlanType> reactivationPlan(Long storeId) {
        Store store = stores.findActiveByStoreId(storeId).orElse(null);
        PaymentSubscription sub = subscriptions.findByStoreId(storeId).orElse(null);
        boolean grace = sub != null && sub.getRenewalFailureDetectedAt() != null && sub.getGraceUntil() != null
                && Instant.now().isBefore(sub.getGraceUntil()) && sub.getStatus() == PaymentSubscriptionStatus.PAST_DUE;
        if (store == null || sub == null || (!grace && store.getEffectivePlan().isBillable()) || store.isCourtesyPremium() || store.isManualPlanOverride()
                || sub.getProvider() != PaymentProviderType.EFI || sub.getProviderEnvironment() != efi.environment()
                || (!grace && (sub.getStatus() != PaymentSubscriptionStatus.ERROR || sub.isAccessActive()))
                || sub.isUpgradePaymentPending() || sub.getUpgradePlan() != null || sub.isCancellationPending()
                || !hasText(sub.getProviderSubscriptionId()) || sub.getPlan() == null || !sub.getPlan().isBillable())
            return Optional.empty();
        return Optional.of(sub.getPlan());
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public void reactivateWithEfi(Long storeId, PlanType displayedPlan, EfiGateway.EfiPayer payer, String paymentToken, String couponCode) {
        stores.findActiveByStoreIdForUpdate(storeId).orElseThrow(() -> new IllegalArgumentException("Loja ativa não encontrada."));
        PlanType previous = reactivationPlan(storeId)
                .orElseThrow(() -> new IllegalArgumentException("A assinatura mudou. Confira seu plano antes de tentar reativar."));
        if (displayedPlan != previous) throw new IllegalArgumentException("O plano anterior mudou. Reabra a página de reativação.");
        if (payer == null || !validPayer(payer) || paymentToken == null || !paymentToken.matches("[a-zA-Z0-9]{20,120}"))
            throw new IllegalArgumentException("Confira os dados do pagador e do cartão.");
        var sub = subscriptions.findByStoreId(storeId).orElseThrow();
        // Preserve the grace deadline through replacement; a successful payment clears it.
        sub.setAccessActive(false); sub.setStatus(PaymentSubscriptionStatus.ERROR);
        payWithEfi(storeId, previous, payer, paymentToken, couponCode);
    }

    public String customerFacingError(String technicalDetail) {
        if (technicalDetail != null && technicalDetail.contains("transaction_checkout_not_enabled")) {
            return "Os pagamentos estão sendo ativados para esta loja. Tente novamente em alguns minutos ou contate o suporte.";
        }
        if (technicalDetail != null && technicalDetail.contains("transaction_default_checkout_url_not_set")) {
            return "O checkout está sendo configurado. Tente novamente em alguns minutos ou contate o suporte.";
        }
        return "Não foi possível iniciar o pagamento agora. Tente novamente ou contate o suporte.";
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public void payWithEfi(Long storeId, PlanType plan, EfiGateway.EfiPayer payer, String paymentToken) {
        payWithEfi(storeId, plan, payer, paymentToken, null);
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public void payWithEfi(Long storeId, PlanType plan, EfiGateway.EfiPayer payer, String paymentToken, String couponCode) {
        payWithEfi(storeId, plan, payer, paymentToken, couponCode, null, null);
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public void payWithEfi(Long storeId, PlanType plan, EfiGateway.EfiPayer payer, String paymentToken, String couponCode,
            BigDecimal quotedFirstAmount, BigDecimal quotedRegularAmount) {
        if (plan == null || !plan.isBillable()) throw new IllegalArgumentException("Selecione um plano pago.");
        if (payer == null || !validPayer(payer) || paymentToken == null || !paymentToken.matches("[a-zA-Z0-9]{20,120}")) {
            throw new IllegalArgumentException("Confira os dados do pagador e do cartão.");
        }
        Store store = stores.findActiveByStoreIdForUpdate(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Loja ativa não encontrada."));
        refreshProfileIfNeeded(store);
        if (!efi.configured() || !efi.supports(store)) throw new IllegalArgumentException("Pagamento Efí indisponível para esta loja.");
        if (plan == PlanType.PREMIUM_ULTRA && !efi.planAvailable(store, plan))
            throw new IllegalArgumentException("O Ultra ainda não está disponível para assinatura.");
        PaymentSubscription local = subscriptions.findByStoreId(storeId).orElse(null);
        boolean pendingPix = local != null && local.getProvider() == PaymentProviderType.EFI_PIX
                && local.getStatus() == PaymentSubscriptionStatus.PENDING && !local.isAccessActive();
        if (local != null && local.getProvider() == PaymentProviderType.EFI_PIX && !pendingPix
                && (local.getStatus() != PaymentSubscriptionStatus.CANCELED || local.isAccessActive())) {
            throw new IllegalArgumentException("Já existe uma recorrência Pix. Confira sua assinatura antes de iniciar outro pagamento.");
        }
        if (local != null && (local.getProvider().isStripeOrCreem() || local.getProvider().isDodo())
                && local.getStatus() == PaymentSubscriptionStatus.PENDING && !hasText(local.getProviderCheckoutId()))
            throw new IllegalStateException("A tentativa anterior no gateway ainda precisa ser conciliada. Contate o suporte.");
        if (local != null && local.getProvider() == PaymentProviderType.EFI
                && local.getStatus() == PaymentSubscriptionStatus.PENDING) {
            if (pendingExpired(local, Instant.now())) {
                expirePendingEfi(storeId);
            } else if (hasText(local.getProviderSubscriptionId())) {
                reconcile(storeId);
            }
            local = subscriptions.findByStoreId(storeId).orElse(local);
            if (local.getStatus() == PaymentSubscriptionStatus.PENDING) {
                throw new IllegalStateException("Aguarde a confirmação do pagamento anterior antes de tentar novamente.");
            }
        }
        if (!pendingPix && local != null && local.getStatus() == PaymentSubscriptionStatus.PENDING
                && local.getProvider() != PaymentProviderType.EFI
                && hasText(local.getProviderSubscriptionId())) {
            if (!router.configured(local.getProvider())) {
                throw new IllegalStateException("Existe uma assinatura pendente no provedor anterior. Contate o suporte antes de tentar outro pagamento.");
            }
            local = reconcile(storeId);
        }
        if (local != null && local.isWinbackRestorePending()) {
            restoreWinbackAmount(local);
            if (local.isWinbackRestorePending())
                throw new PaymentGatewayException("A assinatura anterior precisa ser conciliada antes de uma nova cobrança.");
        }
        if (local != null && local.isAccessActive()) throw new IllegalArgumentException("A loja já possui uma assinatura ativa.");
        if (quotedFirstAmount != null || quotedRegularAmount != null) {
            var preview = hasText(couponCode) ? efiQuote(store, plan, couponCode)
                    : new WinbackDiscountService.Quote(null, efi.amount(plan), efi.amount(plan));
            validateEfiQuote(preview, quotedFirstAmount, quotedRegularAmount);
        }
        if (!pendingPix && local != null && local.getStatus() == PaymentSubscriptionStatus.PENDING
                && local.getProvider() != PaymentProviderType.EFI
                && hasText(local.getProviderSubscriptionId())) {
            router.require(local.getProvider()).cancel(local.getProviderSubscriptionId());
        } else if (local != null && local.getStatus() == PaymentSubscriptionStatus.ERROR
                && local.getProvider() == PaymentProviderType.EFI
                && hasText(local.getProviderSubscriptionId())) {
            // Uma cobrança recusada pode deixar a assinatura remota ativa; não a abandone
            // antes de criar outra para a mesma loja.
            efi.cancel(local.getProviderSubscriptionId());
        } else if (!pendingPix && local != null && local.getStatus() == PaymentSubscriptionStatus.PENDING
                && hasText(local.getProviderCheckoutId()) && local.getProvider() != PaymentProviderType.EFI) {
            if (router.configured(local.getProvider())) {
                router.require(local.getProvider()).cancelCheckout(local.getProviderCheckoutId());
            } else if (local.getProvider() == PaymentProviderType.MERCADO_PAGO) {
                // Sem subscription_id local não há assinatura conhecida para cancelar. Sem
                // as credenciais antigas, substituímos só o checkout local e preservamos o
                // identificador do plano remoto no log para conferência e auditoria.
                LOGGER.warn("payments.checkout.orphaned store_id={} provider={} checkout_id={}",
                        storeId, local.getProvider(), local.getProviderCheckoutId());
            } else {
                throw new IllegalStateException("Checkout pendente em provedor indisponível. Contate o suporte.");
            }
        }
        if (local == null) {
            local = new PaymentSubscription();
            local.setStoreId(storeId);
        }
        String reference = "ncf_" + storeId + "_" + UUID.randomUUID().toString().replace("-", "");
        var quote = winbackDiscounts == null
                ? new WinbackDiscountService.Quote(null, efi.amount(plan), efi.amount(plan))
                : winbackDiscounts.reserve(store, plan, couponCode, reference);
        if (winbackDiscounts == null && hasText(couponCode)) throw new IllegalArgumentException("Cupom indisponível.");
        validateEfiQuote(quote, quotedFirstAmount, quotedRegularAmount);
        if (pendingPix) {
            closePixBeforeCardPayment(storeId, local.getExternalReference());
        }
        local.applyWinbackCoupon(quote.code(), quote.discounted() ? quote.regularAmount() : null,
                quote.discounted() ? quote.firstAmount() : null);
        local.setProvider(PaymentProviderType.EFI);
        local.setProviderEnvironment(efi.environment());
        local.setProviderSubscriptionId(null);
        local.setProviderCheckoutId(null);
        local.setProviderPriceId(efi.planId(plan));
        local.setExternalReference(reference);
        local.captureAnalytics();
        local.setAnalyticsFirstPaymentId(null);
        local.setPayerEmail(payer.email());
        local.setPayerName(payer.name());
        local.capturePayerPhone("+55" + payer.phone());
        local.setPlan(plan);
        local.setCurrency("BRL");
        local.setAmountValue(quote.firstAmount());
        local.setStatus(PaymentSubscriptionStatus.PENDING);
        local.setCancellationRequestedAt(null);
        local.setCancellationByBackoffice(false);
        local.setPendingStartedAt(Instant.now());
        local.setProviderStatus("new");
        local.setCheckoutUrl(null);
        local.setLastPaymentId(null);
        local.setLastPaymentStatus(null);
        local.setLastError(null);
        subscriptions.saveAndFlush(local);
        try {
            String notificationUrl = nuvemshopProperties.appBaseUrl() + "/prod/webhooks/efi3";
            String id = quote.discounted() ? efi.createSubscription(plan, reference, notificationUrl, quote.firstAmount())
                    : efi.createSubscription(plan, reference, notificationUrl);
            local.setProviderSubscriptionId(id);
            // The plan is shared across stores; checkout IDs have a unique database constraint.
            local.setProviderPriceId(efi.planId(plan));
            if (winbackDiscounts != null) winbackDiscounts.bindSubscription(local);
            subscriptions.saveAndFlush(local);
            var paid = efi.pay(id, payer, paymentToken, store.getStoreName());
            var charge = paid == null ? null : paid.path("charge");
            String chargeId = paid == null ? null : paid.path("charge_id").asText(null);
            if (!hasText(chargeId) && charge != null) chargeId = charge.path("id").asText(null);
            String chargeStatus = paid == null ? null : paid.path("status").asText(null);
            if (!hasText(chargeStatus) && charge != null) chargeStatus = charge.path("status").asText(null);
            if (hasText(chargeId)) {
                local.setLastPaymentId(chargeId);
                local.setLastPaymentStatus(chargeStatus);
                if (winbackDiscounts != null) winbackDiscounts.firstPayment(local, chargeId);
                subscriptions.saveAndFlush(local);
            }
            GatewayInvoice invoice = hasText(chargeId) && hasText(chargeStatus)
                    ? new GatewayInvoice(chargeId, id, chargeId, chargeStatus) : null;
            if (winbackDiscounts != null) {
                winbackDiscounts.confirm(local, invoice);
                restoreWinbackAmount(local);
            }
            GatewaySubscription remote;
            try {
                remote = efi.getSubscription(id);
            } catch (RuntimeException ex) {
                // O POST de pagamento já foi aceito. Uma falha na consulta posterior
                // não significa que o cartão falhou; o webhook/GET de cobrança conciliará.
                LOGGER.warn("payments.efi.checkout_reconcile_deferred store_id={} subscription_id={} type={}",
                        storeId, id, ex.getClass().getSimpleName());
                return;
            }
            try {
                invoice = efi.getLatestInvoice(id).orElse(invoice);
            } catch (RuntimeException ex) {
                LOGGER.warn("payments.efi.charge_lookup_deferred store_id={} subscription_id={} type={}",
                        storeId, id, ex.getClass().getSimpleName());
            }
            synchronize(local, remote, invoice, "EFI_CHECKOUT");
            if (invoice != null && "unpaid".equalsIgnoreCase(invoice.paymentStatus())) {
                throw new PaymentGatewayException("O cartão não foi aprovado pela Efí. Confira os dados ou use outro cartão.");
            }
        } catch (RuntimeException ex) {
            local.setLastError(truncate(ex.getMessage()));
            local.setLastSyncedAt(Instant.now());
            subscriptions.save(local);
            throw ex;
        }
    }

    private void closePixBeforeCardPayment(Long storeId, String expectedAttempt) {
        String message = "Já existe uma recorrência Pix. Confira sua assinatura antes de iniciar outro pagamento.";
        try {
            if (!hasText(expectedAttempt) || !closePendingEfiPix(storeId, expectedAttempt, false, "cancelada", null)) {
                throw new IllegalStateException(message);
            }
        } catch (PaymentGatewayException ex) {
            // The card flow has not started. Roll back its coupon reservation if Pix cannot be closed.
            throw new IllegalStateException(message, ex);
        }
    }

    private static void validateEfiQuote(WinbackDiscountService.Quote quote, BigDecimal first, BigDecimal regular) {
        if ((first != null || regular != null) && (first == null || regular == null
                || first.compareTo(quote.firstAmount()) != 0 || regular.compareTo(quote.regularAmount()) != 0))
            throw new IllegalArgumentException("O preço ou o cupom mudou. Confira os valores antes de pagar novamente.");
    }

    private static boolean validPayer(EfiGateway.EfiPayer payer) {
        return hasText(payer.name()) && payer.name().length() <= 120
                && payer.cpf() != null && payer.cpf().matches("\\d{11}")
                && payer.email() != null && payer.email().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")
                && payer.phone() != null && payer.phone().matches("\\d{10,11}")
                && payer.birth() != null && payer.birth().matches("\\d{4}-\\d{2}-\\d{2}");
    }

    public BigDecimal amount(Store store, PlanType plan) {
        PaymentSubscription existing = subscriptions.findByStoreId(store.getStoreId()).orElse(null);
        if (existing != null && (existing.getProvider().isStripeOrCreem() || existing.getProvider().isDodo()) && existing.isAccessActive() && existing.getPlan() == plan)
            return existing.getAmountValue();
        try { return priceGateway(store).map(gateway -> amount(gateway, store, plan)).orElse(BigDecimal.ZERO); }
        catch (IllegalArgumentException ex) { return BigDecimal.ZERO; }
    }

    public boolean analyticsSandbox(Store store) {
        return priceGateway(store).map(gateway -> gateway.environment() == br.com.nuvemcustomfields.entity.PaymentEnvironment.SANDBOX).orElse(false);
    }

    public String currency(Store store) {
        PaymentSubscription existing = subscriptions.findByStoreId(store.getStoreId()).orElse(null);
        if (existing != null && (existing.getProvider().isStripeOrCreem() || existing.getProvider().isDodo()) && existing.isAccessActive()) return existing.getCurrency();
        return priceGateway(store).map(gateway -> gateway.currency(store)).orElse(store.getStoreCurrency());
    }

    private Optional<PaymentGateway> priceGateway(Store store) {
        PaymentSubscription existing = subscriptions.findByStoreId(store.getStoreId()).orElse(null);
        if (existing != null && existing.isAccessActive() && router.operational(existing.getProvider()))
            return Optional.of(router.require(existing.getProvider()));
        return router.forStore(store);
    }

    public Optional<PaymentSubscription> find(Long storeId) {
        return subscriptions.findByStoreId(storeId);
    }

    public boolean planAvailable(Store store, PlanType plan) {
        try {
            PaymentSubscription existing = subscriptions.findByStoreId(store.getStoreId()).orElse(null);
            // An existing sandbox contract can remain active after its test gateway
            // is disabled. Show plans from the current market route in that case,
            // rather than hiding the entire comparison screen.
            PaymentGateway gateway = existing != null && existing.isAccessActive() && router.configured(existing.getProvider())
                    ? router.require(existing.getProvider()) : router.requireForStore(store);
            if (existing != null && existing.isAccessActive() && existing.getProvider().isStripeOrCreem()
                    && !existing.getCurrency().equals(gateway.currency(store))) return false;
            return gateway.planAvailable(store, plan);
        } catch (RuntimeException ex) { return false; }
    }

    public BigDecimal upgradeAmount(Store store, PlanType plan) {
        PaymentSubscription existing = subscriptions.findByStoreId(store.getStoreId()).orElseThrow();
        return amount(router.require(existing.getProvider()), store, plan);
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public boolean upgrade(Long storeId, PlanType targetPlan, BigDecimal confirmedAmount) {
        if (creemUpgrade != null && subscriptions.findByStoreId(storeId)
                .map(local -> local.getProvider() == PaymentProviderType.CREEM).orElse(false)) {
            return creemUpgrade.upgrade(storeId, targetPlan, confirmedAmount);
        }
        Store store = stores.findActiveByStoreIdForUpdate(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Loja ativa nao encontrada."));
        PaymentSubscription subscription = subscriptions.findByStoreId(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Não há assinatura ativa para alterar."));
        if (targetPlan == null || !subscription.isAccessActive()
                || subscription.getStatus() != PaymentSubscriptionStatus.ACTIVE
                || subscription.isCancellationPending() || subscription.getCancellationEffectiveAt() != null
                || subscription.isWinbackRestorePending() || store.isCourtesyPremium()
                || !targetPlan.isUpgradeFrom(subscription.getPlan())
                || !hasText(subscription.getProviderSubscriptionId())) {
            throw new IllegalArgumentException("Selecione um plano superior ao plano atual.");
        }
        if (subscription.getProvider().isDodo())
            throw new IllegalArgumentException("O Dodo ainda não oferece alteração de plano.");
        if (subscription.getProvider() == PaymentProviderType.STRIPE)
            throw new IllegalArgumentException("Para alterar o plano Stripe, entre em contato com o suporte.");
        PaymentGateway gateway = router.require(subscription.getProvider());
        if (subscription.getProviderEnvironment() != gateway.environment() || !gateway.planAvailable(store, targetPlan)) {
            throw new IllegalArgumentException("Plano ainda não disponível para esta assinatura.");
        }
        if (subscription.getUpgradePlan() != null) {
            reconcile(storeId);
            throw new PaymentGatewayException("A alteração anterior está sendo confirmada. Atualize a página antes de tentar novamente.");
        }
        BigDecimal targetAmount = amount(gateway, store, targetPlan);
        if (confirmedAmount == null || targetAmount.compareTo(confirmedAmount) != 0) {
            throw new IllegalArgumentException("O preço mudou. Revise o valor antes de confirmar.");
        }
        GatewaySubscription before = gateway.getSubscription(subscription.getProviderSubscriptionId());
        validateRemote(subscription, before);
        if (!"active".equalsIgnoreCase(before.status()) && !"authorized".equalsIgnoreCase(before.status())
                && !"new_charge".equalsIgnoreCase(before.status())) {
            throw new IllegalArgumentException("A assinatura precisa estar ativa para fazer upgrade.");
        }
        subscription.captureAnalytics();
        if (subscription.getAnalyticsFirstPaymentId() == null) subscription.setAnalyticsFirstPaymentId("legacy");
        subscription.requestUpgrade(targetPlan, targetAmount, gateway.priceId(store, targetPlan));
        subscriptions.saveAndFlush(subscription);
        try {
            gateway.changeSubscriptionPlan(subscription.getProviderSubscriptionId(), store, targetPlan);
            GatewaySubscription remote = gateway.getSubscription(subscription.getProviderSubscriptionId());
            if (!matchesUpgrade(subscription, remote))
                throw new PaymentGatewayException("A alteração está aguardando confirmação do provedor.");
            synchronize(subscription, remote, subscription.getProvider().isStripeOrCreem() ? gateway.getLatestInvoice(remote.id()).orElse(null) : null, "PAYMENT_UPGRADE");
        } catch (RuntimeException ex) {
            throw new PaymentGatewayException("A alteração precisa ser confirmada pelo provedor. Seu acesso atual foi preservado.", ex);
        }
        return true;
    }

    @Transactional
    public String paymentMethodPortal(Long storeId) {
        stores.findActiveByStoreIdForUpdate(storeId).orElseThrow();
        var local = subscriptions.findByStoreId(storeId).orElseThrow();
        if (!local.needsPaymentMethodUpdate()) throw new IllegalStateException("Assinatura alterada.");
        requireProvider(local, local.getProvider());
        var gateway = router.require(local.getProvider());
        var remote = gateway.getSubscription(local.getProviderSubscriptionId());
        validateRemote(local, remote);
        if (!"past_due".equals(remote.status()) || remote.cancellationEffectiveAt() != null
                || !hasText(remote.customerId()) || !remote.customerId().equals(local.getProviderCustomerId())) {
            throw new PaymentGatewayException("Assinatura ou cliente divergente no provedor.");
        }
        return gateway.paymentMethodPortal(remote.customerId(), nuvemshopProperties.appBaseUrl() + "/admin/billing/return");
    }

    public String startDodoCheckout(Long storeId, PlanType plan, String code, BigDecimal first, BigDecimal regular) {
        if (find(storeId).filter(PaymentSubscription::needsPaymentMethodUpdate).isPresent())
            return paymentMethodPortal(storeId);
        Store store=stores.findByStoreId(storeId).orElseThrow();
        var provider=router.requireForStore(store).provider();
        if (provider==PaymentProviderType.DODO && dodoLiveCheckout!=null)
            return dodoLiveCheckout.start(storeId,plan,code,first,regular);
        if (provider==PaymentProviderType.DODO_TEST && dodoTestCheckout!=null)
            return dodoTestCheckout.start(storeId,plan,code,first,regular);
        throw new IllegalArgumentException("O gateway da loja mudou. Reabra os planos antes de pagar.");
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public String startCheckout(Long storeId, PlanType plan) {
        if (plan == null || !plan.isBillable()) {
            throw new IllegalArgumentException("Selecione um plano pago.");
        }
        if (find(storeId).filter(PaymentSubscription::needsPaymentMethodUpdate).isPresent())
            return paymentMethodPortal(storeId);
        if (stripeCheckout != null) {
            Store candidate = stores.findByStoreId(storeId).orElseThrow(() -> new IllegalArgumentException("Loja não encontrada."));
            if (router.forStore(candidate).map(g -> g.provider() == PaymentProviderType.STRIPE).orElse(false))
                return stripeCheckout.start(storeId, plan);
        }
        if (dodoLiveCheckout != null) {
            Store candidate = stores.findByStoreId(storeId).orElseThrow(() -> new IllegalArgumentException("Loja não encontrada."));
            if (router.forStore(candidate).map(g -> g.provider() == PaymentProviderType.DODO).orElse(false))
                return dodoLiveCheckout.start(storeId, plan);
        }
        if (dodoTestCheckout != null) {
            Store candidate = stores.findByStoreId(storeId).orElseThrow(() -> new IllegalArgumentException("Loja não encontrada."));
            if (router.forStore(candidate).map(g -> g.provider() == PaymentProviderType.DODO_TEST).orElse(false))
                return dodoTestCheckout.start(storeId, plan);
        }
        if (creemCheckout != null) {
            Store candidate = stores.findByStoreId(storeId).orElseThrow(() -> new IllegalArgumentException("Loja não encontrada."));
            if (router.forStore(candidate).map(g -> g.provider() == PaymentProviderType.CREEM).orElse(false))
                return creemCheckout.start(storeId, plan);
        }
        Store store = stores.findActiveByStoreIdForUpdate(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Loja ativa nao encontrada."));
        refreshProfileIfNeeded(store);
        PaymentGateway gateway = router.requireForStore(store);
        if (gateway.provider().isDodo())
            throw new PaymentGatewayException("Reabra os planos para iniciar o checkout Dodo de teste.");
        if (gateway.provider() == PaymentProviderType.STRIPE)
            throw new PaymentGatewayException("Reabra os planos para iniciar o checkout Stripe.");
        if (gateway.provider() == PaymentProviderType.CREEM)
            throw new PaymentGatewayException("O perfil da loja foi atualizado. Reabra os planos para iniciar o checkout Creem.");
        PaymentSubscription subscription = subscriptions.findByStoreId(storeId).orElse(null);
        if (plan == PlanType.PREMIUM_ULTRA && !gateway.planAvailable(store, plan))
            throw new IllegalArgumentException("O Ultra ainda não está disponível para assinatura.");
        if (subscription != null && subscription.isWinbackRestorePending()) {
            restoreWinbackAmount(subscription);
            if (subscription.isWinbackRestorePending())
                throw new PaymentGatewayException("A assinatura anterior precisa ser conciliada antes de uma nova cobrança.");
        }
        if (subscription != null && subscription.isAccessActive()) {
            throw new IllegalArgumentException("A loja ja possui uma assinatura ativa.");
        }
        if (attempts != null) {
            Optional<PaymentAttempt> previousAttempt = attempts.findFirstByStoreIdAndStatusInOrderByCreatedAtDesc(storeId,
                    java.util.EnumSet.of(PaymentAttemptStatus.CREATING, PaymentAttemptStatus.UNKNOWN));
            if (previousAttempt.isPresent()) {
                PaymentAttempt attempt = previousAttempt.get();
                if (defaultCheckoutUrlMissing(attempt.getLastError())) {
                    attempt.setStatus(PaymentAttemptStatus.FAILED);
                    attempts.save(attempt);
                } else {
                    throw new IllegalStateException("A criação anterior ainda precisa ser conciliada. Nenhuma nova cobrança foi iniciada.");
                }
            }
        }
        if (subscription != null && subscription.getStatus() == PaymentSubscriptionStatus.PENDING
                && plan == subscription.getPlan()
                && hasText(subscription.getProviderCheckoutId())
                && hasText(subscription.getCheckoutUrl())
                && reusableCheckout(subscription)) {
            return subscription.getCheckoutUrl();
        }
        if (subscription != null && subscription.getStatus() == PaymentSubscriptionStatus.PENDING) {
            PaymentGateway previousGateway = router.require(subscription.getProvider());
            if (hasText(subscription.getProviderSubscriptionId())) {
                previousGateway.cancel(subscription.getProviderSubscriptionId());
                subscription.setProviderSubscriptionId(null);
            }
            if (hasText(subscription.getProviderCheckoutId())) {
                previousGateway.cancelCheckout(subscription.getProviderCheckoutId());
                subscription.setProviderCheckoutId(null);
            }
        }

        if (subscription == null) {
            subscription = new PaymentSubscription();
            subscription.setStoreId(storeId);
        }
        String reference = "ncf_" + storeId + "_" + UUID.randomUUID().toString().replace("-", "");
        PaymentAttempt attempt = null;
        subscription.applyWinbackCoupon(null, null, null);
        subscription.setProvider(gateway.provider());
        subscription.setPayerEmail(null);
        subscription.setPayerName(null);
        subscription.setProviderSubscriptionId(null);
        subscription.setProviderCheckoutId(null);
        subscription.setExternalReference(reference);
        subscription.captureAnalytics();
        subscription.setAnalyticsFirstPaymentId(null);
        subscription.setPlan(plan);
        subscription.setCurrency(gateway.currency(store));
        subscription.setAmountValue(amount(gateway, store, plan));
        subscription.setCountryCode(store.getStoreCountryCode());
        subscription.setProviderEnvironment(gateway.environment());
        subscription.setProviderPriceId(gateway.priceId(store, plan));
        subscription.setStatus(PaymentSubscriptionStatus.PENDING);
        subscription.setCancellationRequestedAt(null);
        subscription.setCancellationByBackoffice(false);
        subscription.setPendingStartedAt(Instant.now());
        subscription.setProviderStatus("pending");
        subscription.setCheckoutUrl(null);
        subscription.setLastError(null);
        subscription.setTechnicalError(null);
        subscriptions.saveAndFlush(subscription);

        try {
            String returnUrl = nuvemshopProperties.appBaseUrl() + "/admin/billing/return";
            GatewayCheckout checkout = gateway.createCheckout(store, plan, reference, returnUrl);
            subscription.setProviderSubscriptionId(checkout.subscriptionId());
            subscription.setProviderCheckoutId(checkout.checkoutResourceId());
            String checkoutUrl = checkout.checkoutUrl();
            if (attempt != null) {
                attempt.setProviderTransactionId(checkout.checkoutResourceId());
                attempt.setStatus(PaymentAttemptStatus.OPEN);
                attempts.save(attempt);
            }
            subscription.setCheckoutUrl(checkoutUrl);
            subscription.setProviderStatus(checkout.providerStatus());
            subscription.setLastSyncedAt(Instant.now());
            subscriptions.save(subscription);
            LOGGER.info("payments.checkout.created store_id={} provider={} plan={} checkout_id={} subscription_id={}",
                    storeId, gateway.provider(), plan, checkout.checkoutResourceId(), checkout.subscriptionId());
            return checkoutUrl;
        } catch (RuntimeException ex) {
            subscription.setStatus(attempt == null ? PaymentSubscriptionStatus.ERROR : PaymentSubscriptionStatus.PENDING);
            subscription.setLastError(customerFacingError(ex.getMessage()));
            subscription.setTechnicalError(truncate(ex.getMessage()));
            subscription.setLastSyncedAt(Instant.now());
            subscriptions.save(subscription);
            if (attempt != null) {
                attempt.setStatus(defaultCheckoutUrlMissing(ex.getMessage())
                        ? PaymentAttemptStatus.FAILED : PaymentAttemptStatus.UNKNOWN);
                attempt.setLastError(truncate(ex.getMessage()));
                attempts.save(attempt);
            }
            throw ex;
        }
    }

    @Transactional
    public PaymentSubscription reconcile(Long storeId) {
        stores.findByStoreIdForUpdate(storeId);
        PaymentSubscription local = subscriptions.findByStoreId(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Assinatura local nao encontrada."));
        return reconcileSubscription(local);
    }

    @Transactional
    public void reconcileEfiPix(Long storeId, String expectedRequestId) {
        if (!hasText(expectedRequestId) || stores.findByStoreIdForUpdate(storeId).isEmpty()) return;
        subscriptions.findByStoreId(storeId)
                .filter(local -> local.getProvider() == PaymentProviderType.EFI_PIX
                        && expectedRequestId.equals(local.getProviderSubscriptionId())
                        && expectedRequestId.equals(local.getExternalReference()))
                .ifPresent(this::reconcileSubscription);
    }

    private PaymentSubscription reconcileSubscription(PaymentSubscription local) {
        if (local.getProviderSubscriptionId() == null) {
            if (local.getProvider() == PaymentProviderType.STRIPE && hasText(local.getProviderCheckoutId()))
                return synchronizeStripeCheckout(local.getProviderCheckoutId());
            if (local.getProvider().isDodo() && hasText(local.getProviderCheckoutId()))
                return synchronizeDodoCheckout(local);
            if (local.getProvider().isStripeOrCreem() && hasText(local.getProviderCheckoutId()))
                return synchronizeCreemCheckout(local.getProviderCheckoutId());
            return local;
        }
        PaymentGateway gateway = router.require(local.getProvider());
        GatewaySubscription remote = gateway.getSubscription(local.getProviderSubscriptionId());
        validateRemote(local, remote);
        if (local.isCancellationPending()) {
            boolean immediate = canCancelUnpaidDodoSubscription(local, remote, gateway);
            if (immediate || (!canceled(remote.status()) && remote.cancellationEffectiveAt() == null)) {
                if (immediate) gateway.cancelImmediately(remote.id());
                else gateway.cancel(remote.id());
                remote = gateway.getSubscription(local.getProviderSubscriptionId());
                validateRemote(local, remote);
            }
            if (!canceled(remote.status()) && (immediate || remote.cancellationEffectiveAt() == null)) {
                throw new PaymentGatewayException("Aguardando a confirmação do cancelamento pelo provedor.");
            }
        }
        Optional<GatewayInvoice> invoice = canceled(remote.status()) && local.getProvider() != PaymentProviderType.EFI && local.getProvider() != PaymentProviderType.EFI_PIX
                ? Optional.empty() : latestInvoice(gateway, local, remote);
        if (local.getProvider() == PaymentProviderType.EFI && local.getStatus() == PaymentSubscriptionStatus.PENDING
                && canceled(remote.status()) && invoice.isPresent()
                && !"canceled".equalsIgnoreCase(invoice.get().paymentStatus())) {
            // A assinatura pode estar cancelada enquanto a cobranca ainda aguarda.
            // Nao libere outra tentativa ate confirmar tambem o cancelamento dela.
            return local;
        }
        return synchronize(local, remote, invoice.orElse(null), "PAYMENT_RECONCILE");
    }

    private boolean canCancelUnpaidDodoSubscription(PaymentSubscription local, GatewaySubscription remote,
            PaymentGateway gateway) {
        if (!local.getProvider().isDodo() || local.isAccessActive() || local.getPaidStartedAt() != null
                || !"pending".equals(remote.status())) return false;
        requireProvider(local, local.getProvider());
        return gateway.getLatestInvoice(remote.id())
                .filter(invoice -> remote.id().equals(invoice.subscriptionId()))
                .map(invoice -> "requires_payment_method".equals(invoice.paymentStatus()))
                .orElse(false);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean expirePendingCheckout(Long storeId) {
        if (stores.findActiveByStoreIdForUpdate(storeId).isEmpty()) return false;
        PaymentSubscription local = subscriptions.findByStoreId(storeId).orElse(null);
        if (local == null || local.getStatus() != PaymentSubscriptionStatus.PENDING || local.isAccessActive()) return false;
        if (local.getProvider() == PaymentProviderType.STRIPE) {
            if (!hasText(local.getProviderCheckoutId())) return false;
            return synchronizeStripeCheckout(local.getProviderCheckoutId()).getStatus() != PaymentSubscriptionStatus.PENDING;
        }
        if (local.getProvider() == PaymentProviderType.EFI) return expirePendingEfi(storeId);
        if (local.getProvider() == PaymentProviderType.EFI_PIX) return expirePendingEfiPix(storeId);
        if (local.getProvider().isDodo()) {
            if (!hasText(local.getProviderCheckoutId())) return false;
            return synchronizeDodoCheckout(local).getStatus() != PaymentSubscriptionStatus.PENDING;
        }
        if (local.getProvider().isStripeOrCreem()) {
            if (!hasText(local.getProviderCheckoutId())) return false; // Unknown response must be reconciled, never replayed.
            PaymentSubscription reconciled = synchronizeCreemCheckout(local.getProviderCheckoutId());
            return reconciled.getStatus() != PaymentSubscriptionStatus.PENDING;
        }
        return false;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void preparePendingCheckout(Long storeId, PlanType requestedPlan) {
        expirePendingCheckout(storeId);
        PaymentSubscription local = subscriptions.findByStoreId(storeId).orElse(null);
        // Older Dodo adapters persisted terminal failed/expired contracts as PAUSED.
        // Read authenticated provider state before deciding whether a new purchase is safe.
        if (local != null && local.getProvider().isDodo() && !local.isAccessActive()
                && hasText(local.getProviderSubscriptionId())
                && java.util.EnumSet.of(PaymentSubscriptionStatus.PAUSED, PaymentSubscriptionStatus.ERROR,
                        PaymentSubscriptionStatus.PAST_DUE).contains(local.getStatus())) {
            requireProvider(local, local.getProvider());
            local = reconcile(storeId);
        }
        if (local == null || local.getStatus() != PaymentSubscriptionStatus.PENDING || local.isAccessActive()
                || (local.getPlan() == requestedPlan && !local.getProvider().isDodo())) return;
        // A checkout may already have created an unpaid subscription. Reconcile it before closing it.
        if (hasText(local.getProviderSubscriptionId())) {
            local = reconcile(storeId);
            if (local.isAccessActive() || local.getStatus() != PaymentSubscriptionStatus.PENDING) return;
            PaymentGateway previous = router.require(local.getProvider());
            if (local.getProvider().isDodo() && !canCancelUnpaidDodoSubscription(local,
                    previous.getSubscription(local.getProviderSubscriptionId()), previous)) return;
            previous.cancelImmediately(local.getProviderSubscriptionId());
            reconcile(storeId);
            return;
        }
        if (local.getProvider() != PaymentProviderType.STRIPE) return;
        // An unknown creation response must still be reconciled before replacement.
        if (!hasText(local.getProviderCheckoutId())) return;
        router.require(local.getProvider()).cancelCheckout(local.getProviderCheckoutId());
        // A payment can finish while the checkout is being closed. Read authenticated state again.
        synchronizeStripeCheckout(local.getProviderCheckoutId());
    }

    private void markExpiredCheckout(PaymentSubscription local, String providerStatus, String message) {
        local.setStatus(PaymentSubscriptionStatus.CANCELED);
        local.setProviderStatus(providerStatus);
        local.setCheckoutUrl(null);
        local.setLastError(message);
        local.setTechnicalError(null);
        if (attempts != null) attempts.findByExternalReference(local.getExternalReference()).ifPresent(attempt -> {
            attempt.setStatus(PaymentAttemptStatus.CANCELED); attempts.save(attempt);
        });
        subscriptions.save(local);
        LOGGER.info("payments.checkout.expired store_id={} provider={} checkout_id={} status={}",
                local.getStoreId(), local.getProvider(), local.getProviderCheckoutId(), providerStatus);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean expirePendingEfiPix(Long storeId) {
        return closePendingEfiPix(storeId, null, true, "expirada", EXPIRED_ATTEMPT_MESSAGE);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean cancelPendingEfiPix(Long storeId, String expectedAttempt) {
        if (!hasText(expectedAttempt)) return false;
        return closePendingEfiPix(storeId, expectedAttempt, false, "cancelada", null);
    }

    private boolean closePendingEfiPix(Long storeId, String expectedAttempt, boolean requireTimeout,
            String recurrenceStatus, String errorMessage) {
        Store store = stores.findActiveByStoreIdForUpdate(storeId).orElse(null);
        if (store == null) return false;
        PaymentSubscription local = subscriptions.findByStoreId(storeId).orElse(null);
        if (local == null || local.getProvider() != PaymentProviderType.EFI_PIX
                || local.getStatus() != PaymentSubscriptionStatus.PENDING || local.isAccessActive()
                || (expectedAttempt != null && !expectedAttempt.equals(local.getExternalReference()))) return false;
        if (!requireTimeout && (local.isCancellationPending()
                || "authorized".equalsIgnoreCase(local.getProviderStatus()))) return false;
        boolean oldAttempt = pendingExpired(local, Instant.now());
        if (requireTimeout && !oldAttempt) return false;
        if (!hasText(local.getProviderSubscriptionId()) || !router.configured(PaymentProviderType.EFI_PIX)
                || !(router.require(PaymentProviderType.EFI_PIX) instanceof EfiScheduledPixGateway pixGateway)) {
            throw new PaymentGatewayException("Não foi possível verificar a tentativa Pix na Efí.");
        }
        if (!Objects.equals(storeId, local.getStoreId())
                || !Objects.equals(local.getExternalReference(), local.getProviderSubscriptionId())
                || local.getProviderEnvironment() == null || local.getProviderEnvironment() != pixGateway.environment()) {
            throw new PaymentGatewayException("A tentativa Pix ainda precisa ser conciliada.");
        }
        var remote = pixGateway.closePending(storeId, local.getProviderSubscriptionId(), recurrenceStatus, oldAttempt);
        if (remote.isPresent()) {
            Optional<GatewayInvoice> invoice = latestInvoice(pixGateway, local, remote.get());
            synchronize(local, remote.get(), invoice.orElse(null),
                    requireTimeout ? "PENDING_TIMEOUT_RECONCILE" : "PAYMENT_RECONCILE");
            return local.getStatus() == PaymentSubscriptionStatus.CANCELED;
        }
        store.setPixProvisionalAccess(null, null);
        stores.save(store);
        markExpiredCheckout(local, recurrenceStatus, errorMessage);
        return true;
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public boolean expirePendingEfi(Long storeId) {
        if (stores.findActiveByStoreIdForUpdate(storeId).isEmpty()) return false;
        PaymentSubscription local = subscriptions.findByStoreId(storeId).orElse(null);
        if (local == null || local.getProvider() != PaymentProviderType.EFI
                || local.getStatus() != PaymentSubscriptionStatus.PENDING || local.isAccessActive()
                || !pendingExpired(local, Instant.now())) return false;
        if (!hasText(local.getProviderSubscriptionId())) {
            if (hasText(local.getLastPaymentId())) {
                throw new PaymentGatewayException("Pagamento anterior sem assinatura identificada. Contate o suporte.");
            }
            local.setStatus(PaymentSubscriptionStatus.ERROR);
            local.setProviderStatus("timeout");
            local.setLastError(EXPIRED_ATTEMPT_MESSAGE);
            subscriptions.save(local);
            return true;
        }
        if (!efi.configured()) {
            throw new PaymentGatewayException("Não foi possível verificar a tentativa anterior na Efí. Contate o suporte.");
        }
        GatewaySubscription remote = efi.getSubscription(local.getProviderSubscriptionId());
        validateRemote(local, remote);
        GatewayInvoice invoice = latestInvoice(efi, local, remote).orElse(null);
        if (invoice != null && invoice.approved()) {
            if ("active".equalsIgnoreCase(remote.status()) || "new_charge".equalsIgnoreCase(remote.status())) {
                synchronize(local, remote, invoice, "PENDING_TIMEOUT_RECONCILE");
            }
            // Um pagamento aprovado nunca deve ser cancelado automaticamente, mesmo que
            // o estado da assinatura ainda nao tenha acompanhado a cobranca.
            return true;
        }
        if (invoice == null && !canceled(remote.status())) {
            throw new PaymentGatewayException("A Efí ainda não informou a cobrança da assinatura. Tente novamente mais tarde.");
        }
        if (invoice != null && !"canceled".equalsIgnoreCase(invoice.paymentStatus())) {
            String chargeStatus = invoice.paymentStatus();
            if (!"new".equalsIgnoreCase(chargeStatus) && !"waiting".equalsIgnoreCase(chargeStatus)
                    && !"unpaid".equalsIgnoreCase(chargeStatus)) {
                throw new PaymentGatewayException("A cobrança anterior ainda precisa ser verificada pela Efí.");
            }
            efi.cancelCharge(invoice.paymentId());
            invoice = efi.getCharge(local.getProviderSubscriptionId(), invoice.paymentId());
            if (invoice.approved()) return true;
            if (!"canceled".equalsIgnoreCase(invoice.paymentStatus())) {
                throw new PaymentGatewayException("Aguardando confirmação do cancelamento da cobrança pela Efí.");
            }
        }
        if (!canceled(remote.status())) {
            efi.cancel(local.getProviderSubscriptionId());
            remote = efi.getSubscription(local.getProviderSubscriptionId());
            validateRemote(local, remote);
            if (!canceled(remote.status())) {
                throw new PaymentGatewayException("Aguardando confirmação do cancelamento da assinatura pela Efí.");
            }
        }
        synchronize(local, remote, invoice, "PENDING_TIMEOUT");
        local.setNextPaymentAt(null);
        local.setLastError(EXPIRED_ATTEMPT_MESSAGE);
        subscriptions.save(local);
        LOGGER.info("payments.efi.pending_expired store_id={} subscription_id={} charge_id={}",
                storeId, local.getProviderSubscriptionId(), invoice == null ? "none" : invoice.paymentId());
        return true;
    }

    private PaymentSubscription synchronizeDodoCheckout(PaymentSubscription local) {
        var gateway = (br.com.nuvemcustomfields.payment.DodoGateway) router.require(local.getProvider());
        requireProvider(local, local.getProvider());
        com.fasterxml.jackson.databind.JsonNode checkout;
        try {
            checkout = gateway.getCheckout(local.getProviderCheckoutId());
        } catch (PaymentGatewayException ex) {
            if (ex.getCause() instanceof org.springframework.web.client.RestClientResponseException http
                    && http.getStatusCode().value() == 404 && !hasText(local.getProviderSubscriptionId())
                    && !hasText(local.getLastPaymentId()) && !local.isAccessActive()
                    && local.getStatus() == PaymentSubscriptionStatus.PENDING) {
                if (dodoCoupons != null) dodoCoupons.releasePending(local.getStoreId(), local.getExternalReference());
                markExpiredCheckout(local, "not_found", "Checkout Dodo não encontrado.");
                return local;
            }
            throw ex;
        }
        if (!Objects.equals(local.getProviderCheckoutId(), br.com.nuvemcustomfields.payment.DodoGateway.text(checkout, "id")))
            throw new IllegalArgumentException("Checkout Dodo divergente da tentativa local.");
        // The redirect/session status never grants access. Payment + subscription are fetched server-side.
        String paymentId = br.com.nuvemcustomfields.payment.DodoGateway.text(checkout, "payment_id");
        if (hasText(paymentId)) return synchronizeFromInvoice(local.getProvider(), paymentId);
        return local;
    }

    private static boolean pendingExpired(PaymentSubscription local, Instant now) {
        return local.getPendingStartedAt() != null
                && !now.isBefore(local.getPendingStartedAt().plus(PENDING_TIMEOUT_MINUTES, ChronoUnit.MINUTES));
    }

    @Transactional
    public PaymentSubscription synchronizeFromSubscription(PaymentProviderType provider, String subscriptionId) {
        PaymentGateway gateway = router.require(provider);
        GatewaySubscription remote = gateway.getSubscription(subscriptionId);
        PaymentSubscription replaced = reconcileReplacedPayment(gateway, remote, null);
        if (replaced != null) return replaced;
        PaymentSubscription local = locate(remote);
        if (provider.isStripeOrCreem() || provider.isDodo()) requireProvider(local, provider);
        return synchronize(local, remote, latestInvoice(gateway, local, remote).orElse(null), "PAYMENT_WEBHOOK");
    }

    @Transactional
    public PaymentSubscription synchronizeFromSubscriptionWithoutPayment(PaymentProviderType provider, String subscriptionId) {
        PaymentGateway gateway = router.require(provider);
        GatewaySubscription remote = gateway.getSubscription(subscriptionId);
        PaymentSubscription replaced = reconcileReplacedPayment(gateway, remote, null);
        if (replaced != null) return replaced;
        PaymentSubscription local = locate(remote);
        if (provider.isStripeOrCreem() || provider.isDodo()) requireProvider(local, provider);
        return synchronize(local, remote, null, "PAYMENT_WEBHOOK");
    }

    private Optional<GatewayInvoice> latestInvoice(PaymentGateway gateway, PaymentSubscription local,
                                                    GatewaySubscription remote) {
        Optional<GatewayInvoice> invoice = gateway.getLatestInvoice(remote.id());
        if (invoice.isEmpty() && gateway instanceof EfiGateway efiGateway
                && hasText(local.getLastPaymentId())) {
            return Optional.of(efiGateway.getCharge(remote.id(), local.getLastPaymentId()));
        }
        return invoice;
    }

    @Transactional
    public PaymentSubscription synchronizeFromInvoice(PaymentProviderType provider, String invoiceId) {
        PaymentGateway gateway = router.require(provider);
        GatewayInvoice invoice = gateway.getInvoice(invoiceId);
        GatewaySubscription remote = gateway.getSubscription(invoice.subscriptionId());
        PaymentSubscription replaced = reconcileReplacedPayment(gateway, remote, invoice);
        if (replaced != null) return replaced;
        PaymentSubscription local = locate(remote);
        if (provider.isStripeOrCreem() || provider.isDodo()) requireProvider(local, provider);
        return synchronize(local, remote, invoice, "PAYMENT_WEBHOOK");
    }

    @Transactional(readOnly = true)
    public boolean shouldShowRefundNotice(Long storeId) {
        return shouldShowRefundNotice(storeId, Instant.now());
    }

    boolean shouldShowRefundNotice(Long storeId, Instant now) {
        // Use the earliest paid-plan activation across subscriptions, never a renewal,
        // checkout creation, free trial or courtesy. Missing history is not a recent start.
        return planEvents.findFirstByStoreIdAndToPlanInAndSourceInOrderByCreatedAtAscIdAsc(storeId,
                        java.util.List.of(PlanType.PREMIUM, PlanType.PREMIUM_PLUS, PlanType.PREMIUM_ULTRA),
                        java.util.List.of("BILLING", "EFI_CHECKOUT", "PAYMENT_WEBHOOK", "PAYMENT_RECONCILE",
                                "STRIPE_CHECKOUT", "CREEM_CHECKOUT",
                                "PENDING_TIMEOUT_RECONCILE", "PENDING_TIMEOUT", "PAYMENT_UPGRADE"))
                .map(PlanEvent::getCreatedAt)
                .filter(start -> !start.isAfter(now)
                        && now.isBefore(start.plus(java.time.Duration.ofDays(7))))
                .isPresent();
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public void cancel(Long storeId) {
        cancel(storeId, null, true);
    }

    @Transactional(noRollbackFor = PaymentGatewayException.class)
    public void cancel(Long storeId, String reason) {
        cancel(storeId, reason, false);
    }

    private void cancel(Long storeId, String reason, boolean byBackoffice) {
        if (reason != null && reason.strip().length() > 2000)
            throw new IllegalArgumentException("Motivo do cancelamento inválido.");
        stores.findByStoreIdForUpdate(storeId);
        PaymentSubscription local = subscriptions.findByStoreId(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Assinatura nao encontrada."));
        if (local.isUpgradePaymentPending() || local.getUpgradePlan() != null)
            throw new IllegalArgumentException("Aguarde a confirmação do upgrade antes de cancelar. Se precisar, entre em contato com o suporte.");
        if (local.getStatus() == PaymentSubscriptionStatus.CANCELED) return;
        if (local.getProvider() == PaymentProviderType.EFI_PIX
                && local.getStatus() == PaymentSubscriptionStatus.PENDING && !local.isAccessActive()) {
            throw new PaymentGatewayException("Use o checkout de Pix para cancelar uma tentativa pendente.");
        }
        PaymentGateway gateway = router.require(local.getProvider());
        if (local.isAccessActive() && hasText(local.getProviderSubscriptionId())) {
            GatewaySubscription remote = gateway.getSubscription(local.getProviderSubscriptionId());
            validateRemote(local, remote);
            if (remote.nextPaymentAt() != null) local.setNextPaymentAt(remote.nextPaymentAt());
            if (local.getNextPaymentAt() == null) {
                throw new IllegalStateException("Não foi possível confirmar o fim do período pago. Contate o suporte antes de cancelar.");
            }
        }
        if (reason != null && !reason.isBlank()) local.setCancellationReason(reason.strip());
        local.setCancellationPending(true);
        if (local.getCancellationRequestedAt() == null || !byBackoffice)
            local.setCancellationByBackoffice(byBackoffice);
        local.setCancellationRequestedAt(Instant.now());
        subscriptions.saveAndFlush(local);
        try {
            if (hasText(local.getProviderSubscriptionId())) {
                reconcile(storeId);
            } else if (hasText(local.getProviderCheckoutId())) {
                gateway.cancelCheckout(local.getProviderCheckoutId());
                local.setStatus(PaymentSubscriptionStatus.CANCELED);
                local.setProviderStatus("canceled");
                local.setCancellationPending(false);
                subscriptions.saveAndFlush(local);
            } else {
                throw new IllegalArgumentException("Assinatura ainda nao foi criada no provedor.");
            }
        } catch (RuntimeException ex) {
            local.setLastError(truncate(ex.getMessage()));
            subscriptions.save(local);
            throw ex;
        }
    }

    @Transactional
    public void expireCanceledAccess() {
        for (PaymentSubscription local : subscriptions.findByStatusAndAccessActiveTrueAndNextPaymentAtLessThanEqual(
                PaymentSubscriptionStatus.CANCELED, Instant.now())) {
            Store store = stores.findByStoreId(local.getStoreId()).orElse(null);
            deactivate(local, store, "PAID_PERIOD_ENDED");
            subscriptions.save(local);
        }
    }

    @Transactional
    public void revokeAccessAfterUninstall(Long storeId) {
        subscriptions.findByStoreId(storeId).ifPresent(local -> {
            deactivate(local, stores.findByStoreId(storeId).orElse(null), "APP_UNINSTALLED");
            subscriptions.save(local);
        });
    }

    private PaymentSubscription synchronize(
            PaymentSubscription local,
            GatewaySubscription remote,
            GatewayInvoice invoice,
            String source
    ) {
        validateRemote(local, remote);
        if (local.getProvider().isDodo() && invoice != null
                && !Objects.equals(remote.id(), invoice.subscriptionId()))
            throw new IllegalArgumentException("Pagamento Dodo divergente da assinatura.");
        if (local.getProvider().isStripeOrCreem() && invoice != null
                && (!Objects.equals(local.getProviderSubscriptionId() == null ? remote.id() : local.getProviderSubscriptionId(), invoice.subscriptionId())
                    || !Objects.equals(local.getCurrency(), invoice.currency())))
            throw new IllegalArgumentException("Pagamento " + (local.getProvider() == PaymentProviderType.STRIPE ? "Stripe" : "Creem")
                    + " divergente da assinatura.");
        if (local.getProvider().isStripeOrCreem() && matchesUpgrade(local, remote)
                && (invoice == null || !invoice.approved() || Objects.equals(invoice.paymentId(), local.getLastPaymentId())))
            throw new PaymentGatewayException("Aguardando confirmação do pagamento proporcional Creem.");
        PlanType sourcePlan = local.getPlan();
        String previousPaymentId = local.getLastPaymentId();
        boolean upgraded = matchesUpgrade(local, remote);
        if (upgraded) {
            local.setPlan(local.getUpgradePlan());
            local.setAmountValue(local.getUpgradeAmount());
            local.setProviderPriceId(local.getUpgradePriceId());
            local.clearUpgrade();
        }
        local.setProviderSubscriptionId(remote.id());
        if (local.getProvider() == PaymentProviderType.EFI && hasText(remote.checkoutResourceId())) {
            local.setProviderPriceId(remote.checkoutResourceId());
            local.setProviderCheckoutId(null);
        } else if (hasText(remote.checkoutResourceId()) && !hasText(local.getProviderCheckoutId())) {
            local.setProviderCheckoutId(remote.checkoutResourceId());
        }
        local.capturePayerPhone(remote.payerPhone());
        if (invoice != null && Objects.equals(remote.id(), invoice.subscriptionId()))
            local.capturePayerPhone(invoice.payerPhone());
        if (hasText(remote.customerId())) local.setProviderCustomerId(remote.customerId());
        if (hasText(remote.priceId())) local.setProviderPriceId(remote.priceId());
        if (remote.currentPeriodStart() != null) local.setCurrentPeriodStart(remote.currentPeriodStart());
        if (remote.currentPeriodEnd() != null) local.setCurrentPeriodEnd(remote.currentPeriodEnd());
        if (remote.cancellationEffectiveAt() != null) local.setCancellationEffectiveAt(remote.cancellationEffectiveAt());
        local.setProviderStatus(remote.status());
        if (remote.nextPaymentAt() != null) local.setNextPaymentAt(remote.nextPaymentAt());
        local.setLastSyncedAt(Instant.now());
        local.setLastError(null);
        if (invoice != null) {
            local.setLastPaymentId(invoice.paymentId());
            local.setLastPaymentStatus(invoice.paymentStatus());
            if (winbackDiscounts != null) {
                winbackDiscounts.confirm(local, invoice);
                restoreWinbackAmount(local);
            }
        }
        stores.findByStoreIdForUpdate(local.getStoreId());
        if (dodoCoupons!=null && local.getProvider().isDodo()) dodoCoupons.confirm(local,remote,invoice);
        Store store = stores.findByStoreId(local.getStoreId())
                .orElseThrow(() -> new IllegalArgumentException("Loja da assinatura nao encontrada."));
        if (upgraded) {
            activate(local, store, "PAYMENT_UPGRADE");
            paymentNotifications.planChanged(local, sourcePlan);
        }
        paymentNotifications.paymentFailed(local, invoice);
        String status = remote.status() == null ? "" : remote.status().toLowerCase();
        if (local.getProvider() == PaymentProviderType.EFI_PIX) {
            Instant until = null;
            if ("authorized".equals(status) && invoice == null && local.getPaidStartedAt() == null
                    && remote.nextPaymentAt() != null && store.isActive()) {
                until = remote.nextPaymentAt().atZone(br.com.nuvemcustomfields.payment.EfiScheduledPixGateway.ZONE)
                        .plusDays(1).toInstant();
            }
            store.setPixProvisionalAccess(until == null ? null : local.getPlan(), until);
        }
        boolean refunded = invoice!=null && ("refunded".equalsIgnoreCase(invoice.paymentStatus())
                || "chargedBack".equalsIgnoreCase(invoice.paymentStatus()));
        if (canceled(status) || (remote.cancellationEffectiveAt()!=null && !refunded)) {
            local.setWebhookDowngradeAfter(null);
            local.setWebhookDowngradeStatus(null);
        }
        if (renewalFailures != null && renewalFailures.apply(local, store, remote, invoice, upgraded, previousPaymentId)) {
            if (!Instant.now().isBefore(local.getGraceUntil())) deactivate(local, store, source);
        } else if (local.getProvider() == PaymentProviderType.STRIPE && "incomplete_expired".equals(status)) {
            markExpiredCheckout(local, status, "A assinatura Stripe incompleta expirou. Você pode tentar novamente.");
            deactivate(local, store, source);
        } else if (local.getProvider() == PaymentProviderType.STRIPE && "incomplete".equals(status)) {
            local.setStatus(PaymentSubscriptionStatus.PENDING);
            deactivate(local, store, source);
        } else if (local.getProvider() == PaymentProviderType.STRIPE && invoice != null
                && java.util.Set.of("refunded", "chargedBack").contains(invoice.paymentStatus())) {
            local.setStatus(canceled(status) || remote.cancellationEffectiveAt() != null
                    ? PaymentSubscriptionStatus.CANCELED : PaymentSubscriptionStatus.PAUSED);
            if (canceled(status) || remote.cancellationEffectiveAt() != null) local.setCancellationPending(false);
            deactivate(local, store, source);
        } else if (terminalDodoContract(local.getProvider(), status)) {
            // Initial creation failed or the term ended. No recurring contract remains to cancel.
            local.setStatus(PaymentSubscriptionStatus.CANCELED);
            local.setCancellationPending(false);
            local.setCheckoutUrl(null);
            deactivate(local, store, source);
            if (attempts != null) attempts.findByExternalReference(local.getExternalReference()).ifPresent(attempt -> {
                // Retain old reference/checkout identity so late events cannot activate a new purchase.
                attempt.setStatus(PaymentAttemptStatus.CANCELED); attempts.save(attempt);
            });
        } else if (local.getProvider().isDodo()
                && ("paused".equals(status) || "cancelled".equals(status)
                    || remote.currentPeriodEnd() == null || !Instant.now().isBefore(remote.currentPeriodEnd())
                    || (invoice != null && "refunded".equals(invoice.paymentStatus())))) {
            local.setStatus("cancelled".equals(status) ? PaymentSubscriptionStatus.CANCELED : PaymentSubscriptionStatus.PAUSED);
            local.setCancellationPending(false); deactivate(local, store, source);
        } else if (remote.cancellationEffectiveAt() != null) {
            if ((local.getProvider().isStripeOrCreem() || local.getProvider().isDodo()) && invoice != null && invoice.approved()
                    && Instant.now().isBefore(remote.cancellationEffectiveAt())) {
                activate(local, store, source); paymentNotifications.enqueue(local, invoice);
                if (local.getProvider().isDodo() && attempts != null)
                    attempts.findByExternalReference(local.getExternalReference()).ifPresent(attempt -> {
                        attempt.setStatus(PaymentAttemptStatus.COMPLETED); attempts.save(attempt);
                    });
            }
            local.setStatus(PaymentSubscriptionStatus.CANCELED);
            local.setCancellationPending(false);
            local.setCancellationEffectiveAt(remote.cancellationEffectiveAt());
            local.setNextPaymentAt(remote.cancellationEffectiveAt());
        } else if (local.getProvider().isStripeOrCreem() && "active".equals(status)
                && invoice != null && invoice.approved()
                && (remote.currentPeriodEnd() == null || !Instant.now().isBefore(remote.currentPeriodEnd()))) {
            local.setStatus(PaymentSubscriptionStatus.PAUSED); deactivate(local, store, source);
        } else if (local.getProvider().isStripeOrCreem() &&
                ("unpaid".equals(status) || "expired".equals(status) || "trialing".equals(status)
                 || (invoice != null && java.util.Set.of("refunded", "chargedBack").contains(invoice.paymentStatus())))) {
            local.setStatus(PaymentSubscriptionStatus.PAUSED);
            deactivate(local, store, source);
        } else if (local.getProvider() == PaymentProviderType.EFI && local.isAccessActive()
                && local.getRenewalFailureDetectedAt() == null && "active".equals(status)
                && invoice != null && "waiting".equalsIgnoreCase(invoice.paymentStatus())) {
            // A new charge can remain waiting while the provider processes the renewal.
            // Keep the paid access until the charge succeeds or fails.
        } else if ("past_due".equals(status) || (local.isAccessActive() && invoice != null && !invoice.approved())) {
            local.setStatus(PaymentSubscriptionStatus.PAST_DUE);
            if (local.getGraceUntil() == null) {
                local.setGraceUntil(Instant.now().plus(graceDays(local.getProvider()), ChronoUnit.DAYS));
            }
            if (!Instant.now().isBefore(local.getGraceUntil())) deactivate(local, store, source);
        } else if (("authorized".equals(status) || "active".equals(status) || "new_charge".equals(status))
                && invoice != null && invoice.approved()) {
            local.setStatus(PaymentSubscriptionStatus.ACTIVE);
            local.setGraceUntil(null);
            local.setCancellationPending(false);
            activate(local, store, source);
            if (upgraded && local.getProvider().isStripeOrCreem()) {
                paymentNotifications.enqueueUpgrade(store, local, sourcePlan, invoice);
            } else {
                paymentNotifications.enqueue(local, invoice);
            }
            if (attempts != null) attempts.findByExternalReference(local.getExternalReference()).ifPresent(attempt -> {
                attempt.setStatus(PaymentAttemptStatus.COMPLETED);
                attempts.save(attempt);
            });
        } else if ("paused".equals(status)) {
            local.setStatus(PaymentSubscriptionStatus.PAUSED);
            deactivate(local, store, source);
        } else if (canceled(status)) {
            if (local.getProvider() == PaymentProviderType.EFI_PIX && invoice != null && invoice.approved()
                    && remote.nextPaymentAt() != null && Instant.now().isBefore(remote.nextPaymentAt())) {
                activate(local, store, source);
                paymentNotifications.enqueue(local, invoice);
            }
            local.setStatus(PaymentSubscriptionStatus.CANCELED);
            local.setCancellationPending(false);
            if (local.getProvider().isStripeOrCreem() || local.getNextPaymentAt() == null
                    || !Instant.now().isBefore(local.getNextPaymentAt())) {
                deactivate(local, store, source);
            }
        } else if (local.getProvider() == PaymentProviderType.EFI && !local.isAccessActive()
                && invoice != null && "unpaid".equalsIgnoreCase(invoice.paymentStatus())) {
            local.setStatus(PaymentSubscriptionStatus.ERROR);
        } else if (!local.isAccessActive()) {
            local.setStatus(PaymentSubscriptionStatus.PENDING);
        }
        if (local.getWebhookDowngradeAfter()!=null && Instant.now().isBefore(local.getWebhookDowngradeAfter())
                && local.isAccessActive() && local.getRenewalFailureDetectedAt()==null) {
            if(local.getStatus()!=PaymentSubscriptionStatus.ACTIVE) local.setWebhookDowngradeStatus(local.getStatus());
            local.setStatus(PaymentSubscriptionStatus.ACTIVE);
        }
        if (local.getProvider() == PaymentProviderType.EFI) {
            LOGGER.info("payments.efi.reconciled store_id={} provider_status={} charge_status={} local_status={} source={}",
                    local.getStoreId(), remote.status(), invoice == null ? "missing" : invoice.paymentStatus(),
                    local.getStatus(), source);
        }
        stores.save(store);
        return subscriptions.save(local);
    }

    @Transactional
    public PaymentSubscription synchronizeStripeCheckout(String checkoutId) {
        var gateway = (br.com.nuvemcustomfields.payment.StripeGateway) router.require(PaymentProviderType.STRIPE);
        var checkout = gateway.getCheckout(checkoutId);
        String reference = br.com.nuvemcustomfields.payment.StripeGateway.required(checkout, "client_reference_id");
        PaymentSubscription replaced = replacedCheckoutOwner(reference, PaymentProviderType.STRIPE, gateway.environment());
        if (replaced != null) {
            if (!checkoutId.equals(br.com.nuvemcustomfields.payment.StripeGateway.required(checkout, "id")))
                throw new IllegalArgumentException("Checkout substituído divergente.");
            String remoteId = br.com.nuvemcustomfields.payment.StripeGateway.resourceId(checkout.path("subscription"));
            return hasText(remoteId) ? synchronizeFromSubscription(PaymentProviderType.STRIPE, remoteId) : replaced;
        }
        PaymentSubscription local = subscriptions.findByExternalReference(reference)
                .orElseThrow(() -> new IllegalArgumentException("Checkout Stripe sem tentativa local."));
        requireProvider(local, PaymentProviderType.STRIPE);
        var metadata = checkout.path("metadata");
        if (!checkoutId.equals(br.com.nuvemcustomfields.payment.StripeGateway.required(checkout, "id"))
                || !"subscription".equals(br.com.nuvemcustomfields.payment.StripeGateway.text(checkout, "mode"))
                || (hasText(local.getProviderCheckoutId()) && !checkoutId.equals(local.getProviderCheckoutId()))
                || !reference.equals(br.com.nuvemcustomfields.payment.StripeGateway.text(metadata, "external_reference"))
                || !local.getStoreId().toString().equals(br.com.nuvemcustomfields.payment.StripeGateway.text(metadata, "store_id"))
                || !Objects.equals(local.getProviderPriceId(), br.com.nuvemcustomfields.payment.StripeGateway.text(metadata, "price_id"))
                || !"AR".equals(br.com.nuvemcustomfields.payment.StripeGateway.text(metadata, "country_code"))
                || !local.getPlan().name().equals(br.com.nuvemcustomfields.payment.StripeGateway.text(metadata, "plan")))
            throw new IllegalArgumentException("Checkout Stripe divergente da tentativa local.");
        local.setProviderCheckoutId(checkoutId);
        String subscriptionId = br.com.nuvemcustomfields.payment.StripeGateway.resourceId(checkout.path("subscription"));
        if (hasText(subscriptionId)) {
            GatewaySubscription remote = gateway.getSubscription(subscriptionId);
            return synchronize(local, remote, gateway.getLatestInvoice(subscriptionId).orElse(null), "STRIPE_CHECKOUT");
        }
        if ("expired".equals(br.com.nuvemcustomfields.payment.StripeGateway.text(checkout, "status"))) {
            markExpiredCheckout(local, "expired", "O checkout Stripe expirou. Você pode tentar novamente.");
        } else if (attempts != null) attempts.findByExternalReference(reference).ifPresent(attempt -> {
            attempt.setProviderTransactionId(checkoutId);
            if (attempt.getStatus() != PaymentAttemptStatus.COMPLETED) attempt.setStatus(PaymentAttemptStatus.OPEN);
            attempts.save(attempt);
        });
        return subscriptions.save(local);
    }

    @Transactional
    public PaymentSubscription synchronizeCreemCheckout(String checkoutId) {
        var gateway = (br.com.nuvemcustomfields.payment.CreemGateway) router.require(PaymentProviderType.CREEM);
        var checkout = gateway.getCheckout(checkoutId);
        String reference = br.com.nuvemcustomfields.payment.CreemGateway.required(checkout, "request_id");
        PaymentSubscription replaced = replacedCheckoutOwner(reference, PaymentProviderType.CREEM, gateway.environment());
        if (replaced != null) {
            if (!checkoutId.equals(br.com.nuvemcustomfields.payment.CreemGateway.required(checkout, "id")))
                throw new IllegalArgumentException("Checkout substituído divergente.");
            String remoteId = br.com.nuvemcustomfields.payment.CreemGateway.resourceId(checkout.path("subscription"));
            return hasText(remoteId) ? synchronizeFromSubscription(PaymentProviderType.CREEM, remoteId) : replaced;
        }
        PaymentSubscription local = subscriptions.findByExternalReference(reference)
                .orElseThrow(() -> new IllegalArgumentException("Checkout Creem sem tentativa local."));
        requireProvider(local, PaymentProviderType.CREEM);
        if (local.getProviderEnvironment() != gateway.environment()
                || (hasText(local.getProviderCheckoutId()) && !Objects.equals(local.getProviderCheckoutId(), checkoutId))
                || !Objects.equals(local.getProviderPriceId(), br.com.nuvemcustomfields.payment.CreemGateway.resourceId(checkout.path("product")))
                || !Objects.equals(local.getStoreId().toString(), br.com.nuvemcustomfields.payment.CreemGateway.text(checkout.path("metadata"), "store_id")))
            throw new IllegalArgumentException("Checkout Creem divergente da tentativa local.");
        local.setProviderCheckoutId(checkoutId);
        if (attempts != null) attempts.findByExternalReference(reference).ifPresent(attempt -> {
            attempt.setProviderTransactionId(checkoutId);
            if (attempt.getStatus() != PaymentAttemptStatus.COMPLETED) attempt.setStatus(PaymentAttemptStatus.OPEN);
            attempts.save(attempt);
        });
        String id = br.com.nuvemcustomfields.payment.CreemGateway.resourceId(checkout.path("subscription"));
        if (hasText(id)) {
            GatewaySubscription remote = gateway.getSubscription(id);
            return synchronize(local, remote, gateway.getLatestInvoice(id).orElse(null), "CREEM_CHECKOUT");
        }
        if ("expired".equals(br.com.nuvemcustomfields.payment.CreemGateway.text(checkout, "status"))) {
            local.setStatus(PaymentSubscriptionStatus.CANCELED);
            local.setProviderStatus("expired");
            local.setLastSyncedAt(Instant.now());
            local.setCheckoutUrl(null);
            if (attempts != null) attempts.findByExternalReference(reference).ifPresent(attempt -> {
                attempt.setStatus(PaymentAttemptStatus.CANCELED); attempts.save(attempt);
            });
        }
        return subscriptions.save(local);
    }

    private void requireProvider(PaymentSubscription local, PaymentProviderType provider) {
        if (local.getProvider() != provider || local.getProviderEnvironment() != router.require(provider).environment())
            throw new IllegalArgumentException("Gateway ou ambiente da assinatura divergente.");
    }

    private PaymentSubscription replacedCheckoutOwner(String reference, PaymentProviderType provider, PaymentEnvironment environment) {
        if (attempts == null) return null;
        PaymentAttempt attempt = attempts.findByExternalReference(reference).orElse(null);
        if (attempt == null || !java.util.EnumSet.of(PaymentAttemptStatus.REPLACED,
                PaymentAttemptStatus.REPLACED_PAID, PaymentAttemptStatus.REPLACED_CLOSED,
                PaymentAttemptStatus.CANCELED).contains(attempt.getStatus())) return null;
        if (attempt.getProvider() != provider || attempt.getEnvironment() != environment)
            throw new IllegalArgumentException("Provedor ou ambiente da tentativa substituída divergente.");
        stores.findByStoreIdForUpdate(attempt.getStoreId());
        PaymentSubscription current = subscriptions.findByStoreId(attempt.getStoreId()).orElseThrow();
        return Objects.equals(reference, current.getExternalReference()) ? null : current;
    }

    @Transactional
    public void reconcileReplacedCheckout(String reference) {
        if (attempts == null) return;
        PaymentAttempt attempt = attempts.findByExternalReference(reference).orElseThrow();
        stores.findByStoreIdForUpdate(attempt.getStoreId());
        if (attempt.getStatus() != PaymentAttemptStatus.REPLACED || !hasText(attempt.getProviderTransactionId())) return;
        PaymentGateway gateway = router.require(attempt.getProvider());
        if (attempt.getEnvironment() != gateway.environment()) return;
        String checkoutId = attempt.getProviderTransactionId();
        com.fasterxml.jackson.databind.JsonNode checkout;
        String subscriptionId;
        if (gateway instanceof br.com.nuvemcustomfields.payment.DodoGateway dodo) {
            checkout = dodo.getCheckout(checkoutId);
            if (!checkoutId.equals(br.com.nuvemcustomfields.payment.DodoGateway.text(checkout, "id")))
                throw new IllegalArgumentException("Checkout substituído divergente.");
            String paymentId = br.com.nuvemcustomfields.payment.DodoGateway.text(checkout, "payment_id");
            if (hasText(paymentId)) {
                GatewayInvoice invoice = gateway.getInvoice(paymentId);
                GatewaySubscription remote = gateway.getSubscription(invoice.subscriptionId());
                if (!reference.equals(remote.externalReference())) throw new IllegalArgumentException("Referência substituída divergente.");
                reconcileReplacedPayment(gateway, remote, invoice);
                return;
            }
            subscriptionId = null;
        } else if (gateway instanceof br.com.nuvemcustomfields.payment.CreemGateway creem) {
            checkout = creem.getCheckout(checkoutId);
            if (!checkoutId.equals(br.com.nuvemcustomfields.payment.CreemGateway.text(checkout, "id"))
                    || !reference.equals(br.com.nuvemcustomfields.payment.CreemGateway.text(checkout, "request_id")))
                throw new IllegalArgumentException("Checkout substituído divergente.");
            subscriptionId = br.com.nuvemcustomfields.payment.CreemGateway.resourceId(checkout.path("subscription"));
        } else return;
        if (hasText(subscriptionId)) {
            GatewaySubscription remote = gateway.getSubscription(subscriptionId);
            if (!reference.equals(remote.externalReference())) throw new IllegalArgumentException("Referência substituída divergente.");
            reconcileReplacedPayment(gateway, remote, null);
        } else {
            String status = checkout.path("status").asText(checkout.path("payment_status").asText());
            attempt.setStatus(java.util.Set.of("expired", "cancelled", "canceled").contains(status)
                    ? PaymentAttemptStatus.REPLACED_CLOSED : PaymentAttemptStatus.REPLACED);
            attempts.saveAndFlush(attempt);
        }
    }

    private PaymentSubscription reconcileReplacedPayment(PaymentGateway gateway, GatewaySubscription remote, GatewayInvoice invoice) {
        if (attempts == null || !hasText(remote.externalReference())) return null;
        PaymentAttempt attempt = attempts.findByExternalReference(remote.externalReference()).orElse(null);
        if (attempt == null || !java.util.EnumSet.of(PaymentAttemptStatus.REPLACED,
                PaymentAttemptStatus.REPLACED_PAID, PaymentAttemptStatus.REPLACED_CLOSED,
                PaymentAttemptStatus.CANCELED).contains(attempt.getStatus())) return null;
        stores.findByStoreIdForUpdate(attempt.getStoreId());
        PaymentSubscription current = subscriptions.findByStoreId(attempt.getStoreId()).orElseThrow();
        if (Objects.equals(current.getExternalReference(), remote.externalReference())) return null;
        if (attempt.getProvider() != gateway.provider() || attempt.getEnvironment() != gateway.environment())
            throw new IllegalArgumentException("Provedor ou ambiente da tentativa substituída divergente.");
        if (invoice == null) invoice = gateway.getLatestInvoice(remote.id()).orElse(null);
        if (invoice != null && !Objects.equals(remote.id(), invoice.subscriptionId()))
            throw new IllegalArgumentException("Pagamento divergente da tentativa substituída.");
        if (!canceled(remote.status()) && !terminalDodoContract(gateway.provider(), remote.status())) {
            gateway.cancelImmediately(remote.id());
            if (!canceled(gateway.getSubscription(remote.id()).status()))
                throw new PaymentGatewayException("Cancelamento da assinatura substituída ainda não confirmado.");
        }
        if (invoice != null && invoice.approved()) {
            if (attempt.getStatus() != PaymentAttemptStatus.REPLACED_PAID)
                LOGGER.error("payments.replaced_checkout.paid store_id={} provider={} subscription_id={} payment_id={}",
                        attempt.getStoreId(), attempt.getProvider(), remote.id(), invoice.paymentId());
            attempt.setStatus(PaymentAttemptStatus.REPLACED_PAID);
            attempt.setLastError("Pagamento recebido em checkout substituído. Assinatura encerrada; verificar reembolso no provedor.");
        } else if (attempt.getStatus() != PaymentAttemptStatus.REPLACED_PAID) {
            attempt.setStatus(terminalDodoContract(gateway.provider(), remote.status())
                    ? PaymentAttemptStatus.REPLACED_CLOSED : PaymentAttemptStatus.REPLACED);
        }
        attempts.saveAndFlush(attempt);
        return current;
    }

    private static boolean terminalDodoContract(PaymentProviderType provider, String status) {
        return provider.isDodo() && ("failed".equals(status) || "expired".equals(status));
    }

    private PaymentSubscription locate(GatewaySubscription remote) {
        Optional<PaymentSubscription> local = hasText(remote.id())
                ? subscriptions.findByProviderSubscriptionId(remote.id()) : Optional.empty();
        if (local.isEmpty() && hasText(remote.checkoutResourceId())) {
            local = subscriptions.findByProviderCheckoutId(remote.checkoutResourceId());
        }
        if (local.isEmpty() && hasText(remote.externalReference())) {
            local = subscriptions.findByExternalReference(remote.externalReference());
        }
        return local
                .orElseThrow(() -> new IllegalArgumentException("Assinatura notificada nao pertence a uma loja."));
    }

    private void validateRemote(PaymentSubscription local, GatewaySubscription remote) {
        if (local.getProvider() == PaymentProviderType.STRIPE) {
            requireProvider(local, PaymentProviderType.STRIPE);
            if (!Objects.equals(local.getExternalReference(), remote.externalReference())
                    || !Objects.equals(local.getProviderPriceId(), remote.priceId()))
                throw new IllegalArgumentException("Preço ou referência Stripe divergente da tentativa local.");
        }
        if (hasText(local.getProviderSubscriptionId()) && !Objects.equals(local.getProviderSubscriptionId(), remote.id()))
            throw new IllegalArgumentException("Identificador de assinatura divergente.");
        if (matchesUpgrade(local, remote)) {
            if (hasText(remote.externalReference()) && !Objects.equals(local.getExternalReference(), remote.externalReference()))
                throw new IllegalArgumentException("Referencia externa da assinatura divergente.");
            return;
        }
        if (local.getProvider().isDodo()
                && (!Objects.equals(local.getProviderPriceId(), remote.priceId())
                    || !Objects.equals(local.getExternalReference(), remote.externalReference())))
            throw new IllegalArgumentException("Produto ou referência Dodo divergente da tentativa local.");
        if (local.getProvider().isStripeOrCreem()
                && !Objects.equals(local.getProviderPriceId(), remote.priceId()))
            throw new IllegalArgumentException("Produto Creem divergente da assinatura.");
        String expectedResource = hasText(local.getProviderPriceId()) ? local.getProviderPriceId() : local.getProviderCheckoutId();
        if (hasText(expectedResource) && hasText(remote.checkoutResourceId())
                && !Objects.equals(expectedResource, remote.checkoutResourceId())) {
            throw new IllegalArgumentException("Plano de checkout da assinatura divergente.");
        }
        if (hasText(remote.externalReference())
                && !Objects.equals(local.getExternalReference(), remote.externalReference())) {
            throw new IllegalArgumentException("Referencia externa da assinatura divergente.");
        }
        // Dodo can represent a localized recurring checkout in the product base
        // currency even when the authenticated payment was collected in the
        // catalog's regional currency. This is safe only for a product still
        // bound to a validated local catalog entry; product and reference were
        // checked above.
        if (local.getProvider().isDodo() && hasValidatedDodoCatalogPrice(local)) return;
        boolean restoringFullPrice = local.isWinbackRestorePending() && local.getWinbackCouponCode() != null
                && local.getWinbackRegularAmount() != null
                && local.getWinbackRegularAmount().compareTo(remote.amount()) == 0;
        if (!local.getCurrency().equalsIgnoreCase(remote.currency())
                || (local.getAmountValue().compareTo(remote.amount()) != 0 && !restoringFullPrice)) {
            throw new IllegalArgumentException("Valor ou moeda da assinatura divergente.");
        }
    }

    private boolean hasValidatedDodoCatalogPrice(PaymentSubscription local) {
        if (catalog == null || !hasText(local.getCountryCode()) || local.getPlan() == null) return false;
        return catalog.findByProviderAndEnvironmentAndCountryCodeIgnoreCaseAndPlan(
                        local.getProvider(), local.getProviderEnvironment(), local.getCountryCode(), local.getPlan())
                // The subscription retains the product ID it was created with.
                // A later validated catalog refresh may replace that product ID,
                // but must not invalidate an already authenticated checkout.
                .filter(price -> price.isValidated())
                .isPresent();
    }

    private boolean matchesUpgrade(PaymentSubscription local, GatewaySubscription remote) {
        if (local.isUpgradePaymentPending() && !Objects.equals(local.getNextPaymentAt(), remote.nextPaymentAt())) return false;
        if (local.getUpgradePlan() == null || remote.amount() == null
                || !local.getCurrency().equalsIgnoreCase(remote.currency())
                || local.getUpgradeAmount().compareTo(remote.amount()) != 0
                || (!"active".equalsIgnoreCase(remote.status()) && !"authorized".equalsIgnoreCase(remote.status())
                    && !"new_charge".equalsIgnoreCase(remote.status()))) return false;
        String remotePrice = local.getProvider().isStripeOrCreem() ? remote.priceId() : remote.checkoutResourceId();
        return !hasText(local.getUpgradePriceId()) || Objects.equals(local.getUpgradePriceId(), remotePrice);
    }

    private void restoreWinbackAmount(PaymentSubscription local) {
        if (!local.isWinbackRestorePending()) return;
        try {
            winbackDiscounts.restore(local);
        } catch (RuntimeException ex) {
            // The first charge can already be accepted; keep the durable restoration task.
            LOGGER.warn("winback.discount.restore_deferred type={}", ex.getClass().getSimpleName());
        }
    }

    public WinbackDiscountService.Quote efiQuote(Store store, PlanType plan) {
        return winbackDiscounts == null ? new WinbackDiscountService.Quote(null, efi.amount(plan), efi.amount(plan))
                : winbackDiscounts.quote(store, plan);
    }

    public WinbackDiscountService.Quote efiQuote(Store store, PlanType plan, String couponCode) {
        if (couponCode == null || couponCode.isBlank()) return efiQuote(store, plan);
        if (winbackDiscounts == null) throw new IllegalArgumentException("Cupom indisponível.");
        return winbackDiscounts.quote(store, plan, couponCode);
    }

    @Transactional
    public void expireRenewalGrace() {
        for (Long id : subscriptions.findExpiredRenewalGraceStoreIds(Instant.now(),
                java.util.List.of(PlanType.PREMIUM, PlanType.PREMIUM_PLUS, PlanType.PREMIUM_ULTRA))) {
            try {
                Store store = stores.findActiveByStoreIdForUpdate(id).orElse(null);
                if (store == null) continue;
                var sub = subscriptions.findByStoreId(id).orElse(null);
                if (sub == null || sub.getRenewalFailureDetectedAt() == null || sub.getGraceUntil() == null
                        || Instant.now().isBefore(sub.getGraceUntil())) continue;
                if (hasText(sub.getProviderSubscriptionId())) sub = reconcile(id);
                if (sub.getRenewalFailureDetectedAt() != null && sub.getGraceUntil() != null
                        && !Instant.now().isBefore(sub.getGraceUntil())) {
                    sub.setStatus(sub.getProvider() == PaymentProviderType.EFI ? PaymentSubscriptionStatus.ERROR : PaymentSubscriptionStatus.PAST_DUE);
                    deactivate(sub, store, "RENEWAL_GRACE_EXPIRED"); subscriptions.save(sub);
                }
            } catch (RuntimeException ex) {
                LOGGER.warn("payments.renewal_grace.check_failed store_id={} type={}", id, ex.getClass().getSimpleName());
            }
        }
    }

    @Transactional
    public void expireWebhookDowngrades() {
        for(Long id:subscriptions.findExpiredWebhookDowngrades(Instant.now())) {
            try {
                Store store=stores.findActiveByStoreIdForUpdate(id).orElse(null);
                if(store==null)continue;
                var sub=subscriptions.findByStoreId(id).orElse(null);
                if(sub==null || sub.getWebhookDowngradeAfter()==null || Instant.now().isBefore(sub.getWebhookDowngradeAfter()))continue;
                try { if(hasText(sub.getProviderSubscriptionId())) sub=reconcile(id); }
                catch(RuntimeException ex) { LOGGER.warn("payments.webhook_delay.reconcile_failed store_id={} type={}",id,ex.getClass().getSimpleName()); }
                if(sub.getWebhookDowngradeAfter()!=null && !Instant.now().isBefore(sub.getWebhookDowngradeAfter())) {
                    if(sub.getStatus()==PaymentSubscriptionStatus.ACTIVE)
                        sub.setStatus(sub.getWebhookDowngradeStatus()==null ? PaymentSubscriptionStatus.PAST_DUE : sub.getWebhookDowngradeStatus());
                    sub.setWebhookDowngradeAfter(null);
                    deactivate(sub,store,"WEBHOOK_DELAY_EXPIRED");subscriptions.save(sub);
                }
            } catch(RuntimeException ex) { LOGGER.warn("payments.webhook_delay.expire_failed store_id={} type={}",id,ex.getClass().getSimpleName()); }
        }
    }

    private void activate(PaymentSubscription local, Store store, String source) {
        local.markPaidStartedAt(Instant.now());
        local.setWebhookDowngradeAfter(null);
        local.setWebhookDowngradeStatus(null);
        local.setAccessActive(true);
        if (store.isManualPlanOverride()) return;
        PlanType previous = store.getPlan();
        store.setBillingSuspended(false);
        // A confirmed paid subscription replaces any active courtesy immediately.
        // Pending or failed checkouts leave the courtesy untouched.
        store.setCourtesyPremium(false);
        store.setCourtesyPremiumReason(null);
        store.setPremiumBonusExpiresAt(null);
        store.setPremiumBonusPlan(null);
        if (previous != local.getPlan()) {
            store.setPlan(local.getPlan());
            event(store.getStoreId(), previous, local.getPlan(), source);
        }
    }

    private void deactivate(PaymentSubscription local, Store store, String source) {
        if (store != null && local.getProvider() == PaymentProviderType.EFI_PIX)
            store.setPixProvisionalAccess(null, null);
        if (!"APP_UNINSTALLED".equals(source) && !canceled(local.getProviderStatus()) && store != null && !store.isManualPlanOverride() && !store.isCourtesyPremium()
                && store.getEffectivePlan().isBillable() && (local.isAccessActive() || "PAYMENT_WEBHOOK".equals(source))) {
            if (local.getWebhookDowngradeAfter()==null && "PAYMENT_WEBHOOK".equals(source)
                    && (local.getGraceUntil()==null || Instant.now().isBefore(local.getGraceUntil())))
                local.setWebhookDowngradeAfter(Instant.now().plus(java.time.Duration.ofHours(1)));
            if (local.getWebhookDowngradeAfter()!=null && Instant.now().isBefore(local.getWebhookDowngradeAfter())) {
                local.setAccessActive(true);
                return;
            }
        }
        local.setWebhookDowngradeAfter(null);
        local.setWebhookDowngradeStatus(null);
        local.setAccessActive(false);
        if (store != null && store.getPlan().isBillable() && !store.isCourtesyPremium()
                && !store.isManualPlanOverride()) {
            PlanType previous = store.getPlan();
            store.setPlan(PlanType.FREE);
            store.setBillingSuspended(false);
            stores.save(store);
            event(store.getStoreId(), previous, PlanType.FREE, source);
        }
    }

    private void event(Long storeId, PlanType from, PlanType to, String source) {
        PlanEvent event = new PlanEvent();
        event.setStoreId(storeId);
        event.setFromPlan(from);
        event.setToPlan(to);
        event.setSource(source);
        planEvents.save(event);
    }

    private void refreshProfileIfNeeded(Store store) {
        if (store.getStoreCountryCode() != null && store.getStoreCurrency() != null && store.getStoreEmail() != null) return;
        try {
            var profile = nuvemshopApi.getStoreProfile(store);
            store.setStoreName(profile.name());
            store.setStoreCountryCode(profile.countryCode());
            store.setStoreCurrency(profile.currency());
            store.setStoreEmail(profile.email());
            stores.save(store);
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.store_profile.refresh_failed store_id={} message={}", store.getStoreId(), ex.getMessage());
        }
    }

    private static String truncate(String value) {
        if (value == null) return null;
        return value.length() <= 500 ? value : value.substring(0, 500);
    }
    private static boolean defaultCheckoutUrlMissing(String value) {
        return value != null && value.contains("transaction_default_checkout_url_not_set");
    }
    private static boolean hasText(String value) { return value != null && !value.isBlank(); }
    private static boolean canceled(String status) {
        return "cancelled".equalsIgnoreCase(status) || "canceled".equalsIgnoreCase(status);
    }
    private BigDecimal amount(PaymentGateway gateway, Store store, PlanType plan) {
        PaymentProviderType provider = gateway.provider();
        return (provider != null && provider.isStripeOrCreem())
                || provider == PaymentProviderType.DODO || provider == PaymentProviderType.DODO_TEST
                ? gateway.amount(store, plan) : gateway.amount(plan);
    }
    private int graceDays(PaymentProviderType provider) {
        if (provider == PaymentProviderType.STRIPE) return ((br.com.nuvemcustomfields.payment.StripeGateway) router.require(provider)).graceDays();
        if (provider == PaymentProviderType.CREEM) return ((br.com.nuvemcustomfields.payment.CreemGateway) router.require(provider)).graceDays();
        return mercadoPagoProperties.safeGraceDays();
    }
    private boolean reusableCheckout(PaymentSubscription subscription) {
        return true;
    }
}
