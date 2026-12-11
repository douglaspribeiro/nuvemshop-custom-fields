package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.payment.*;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Commit the reservation before HTTP; never hold the store lock during the remote call. */
public abstract class DodoCheckoutService {
    private final StoreRepository stores;
    private final PaymentSubscriptionRepository subscriptions;
    private final PaymentAttemptRepository attempts;
    private final PaymentGatewayRouter router;
    private final DodoGateway gateway;
    private final NuvemshopProperties properties;
    private final TransactionTemplate transaction;
    private org.springframework.beans.factory.ObjectProvider<PaymentSubscriptionService> subscriptionService;
    private DodoCouponService coupons;
    @org.springframework.beans.factory.annotation.Autowired
    public void setCoupons(DodoCouponService coupons) { this.coupons=coupons; }

    @org.springframework.beans.factory.annotation.Autowired
    public void setSubscriptionService(org.springframework.beans.factory.ObjectProvider<PaymentSubscriptionService> service) {
        this.subscriptionService = service;
    }

    public DodoCheckoutService(StoreRepository stores, PaymentSubscriptionRepository subscriptions,
            PaymentAttemptRepository attempts, PaymentGatewayRouter router, DodoGateway gateway,
            NuvemshopProperties properties, PlatformTransactionManager manager) {
        this.stores = stores; this.subscriptions = subscriptions; this.attempts = attempts;
        this.router = router; this.gateway = gateway; this.properties = properties;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public String start(Long storeId, PlanType plan) { return start(storeId,plan,null,null,null); }
    public String start(Long storeId, PlanType plan, String couponCode, java.math.BigDecimal quotedFirst, java.math.BigDecimal quotedRegular) {
        String normalized=couponCode==null || couponCode.isBlank()?null:couponCode.strip().toUpperCase(Locale.ROOT);
        // An existing hosted checkout cannot safely be replaced with another discount.
        PaymentSubscription pending=subscriptions.findByStoreId(storeId).orElse(null);
        if (coupons!=null && pending!=null && pending.getStatus()==PaymentSubscriptionStatus.PENDING) {
            var owner=stores.findByStoreId(storeId).orElseThrow();
            if (!owner.isActive() || owner.isErasurePending() || owner.getAccessBlockedAt()!=null
                    || router.requireForStore(owner).provider()!=gateway.provider() || !gateway.planAvailable(owner,plan))
                throw new IllegalArgumentException("O checkout anterior não está disponível para esta loja.");
        }
        if (coupons!=null && pending!=null && pending.getStatus()==PaymentSubscriptionStatus.PENDING) {
            String reserved=coupons.reservedCode(pending.getExternalReference());
            if (reserved!=null || normalized!=null) {
                if (pending.getPlan()!=plan || pending.getProvider()!=gateway.provider()
                        || !Objects.equals(reserved,normalized))
                    throw new IllegalArgumentException("Já existe um checkout aberto. Retome o pagamento anterior antes de alterar o plano ou o cupom.");
                if (pending.getCheckoutUrl()!=null && !pending.getCheckoutUrl().isBlank()) return pending.getCheckoutUrl();
            }
        }
        DodoCouponService.Quote quote=null;
        if (normalized!=null) {
            if (coupons==null) throw new IllegalArgumentException("Cupom Dodo indisponível.");
            Store candidate=stores.findByStoreId(storeId).orElseThrow();
            quote=coupons.quote(candidate,plan,normalized);
            if (quotedFirst==null || quotedRegular==null || quote.first().compareTo(quotedFirst)!=0 || quote.regular().compareTo(quotedRegular)!=0)
                throw new IllegalArgumentException("O preço ou o cupom mudou. Confira o resumo antes de pagar.");
        }
        final DodoCouponService.Quote promotion=quote;
        if (subscriptionService != null) subscriptionService.getObject().preparePendingCheckout(storeId, plan);
        Reservation reservation = transaction.execute(status -> reserve(storeId, plan,promotion,normalized));
        if (reservation.checkoutUrl() != null) return reservation.checkoutUrl();
        try {
            GatewayCheckout checkout = promotion==null
                    ? gateway.createCheckout(reservation.store(),plan,reservation.reference(),properties.appBaseUrl()+"/admin/billing/return")
                    : gateway.createCheckout(reservation.store(),plan,reservation.reference(),properties.appBaseUrl()+"/admin/billing/return",promotion.code());
            return transaction.execute(status -> {
                PaymentSubscription local = current(storeId, reservation.reference());
                if (local.getProviderCheckoutId() != null && !local.getProviderCheckoutId().equals(checkout.checkoutResourceId()))
                    throw new PaymentGatewayException("O Dodo retornou outro checkout para esta tentativa.");
                local.setProviderCheckoutId(checkout.checkoutResourceId()); local.setCheckoutUrl(checkout.checkoutUrl());
                if (!local.isAccessActive()) local.setProviderStatus(checkout.providerStatus());
                subscriptions.saveAndFlush(local);
                PaymentAttempt attempt = attempts.findByExternalReference(reservation.reference()).orElseThrow();
                attempt.setProviderTransactionId(checkout.checkoutResourceId());
                if (attempt.getStatus() != PaymentAttemptStatus.COMPLETED) attempt.setStatus(PaymentAttemptStatus.OPEN);
                attempts.saveAndFlush(attempt);
                return checkout.checkoutUrl();
            });
        } catch (RuntimeException ex) {
            transaction.executeWithoutResult(status -> {
                PaymentSubscription local = current(storeId, reservation.reference());
                if (!local.isAccessActive()) {
                    local.setLastError("O pagamento está aguardando confirmação. Contate o suporte antes de iniciar outra tentativa.");
                    local.setTechnicalError("Não foi possível confirmar a resposta Dodo.");
                    subscriptions.saveAndFlush(local);
                }
                PaymentAttempt attempt = attempts.findByExternalReference(reservation.reference()).orElseThrow();
                if (attempt.getStatus() != PaymentAttemptStatus.COMPLETED) {
                    attempt.setStatus(PaymentAttemptStatus.UNKNOWN);
                    attempt.setLastError("Resposta Dodo indeterminada; verificar o checkout no gateway.");
                    attempts.saveAndFlush(attempt);
                }
            });
            throw ex;
        }
    }
    private Reservation reserve(Long storeId, PlanType plan,DodoCouponService.Quote promotion,String code) {
        Store store = stores.findActiveByStoreIdForUpdate(storeId).orElseThrow(() -> new IllegalArgumentException("Loja ativa não encontrada."));
        if (router.requireForStore(store).provider() != gateway.provider() || !gateway.planAvailable(store, plan))
            throw new IllegalArgumentException("Plano Dodo indisponível para esta loja.");
        PaymentSubscription local = subscriptions.findByStoreId(storeId).orElse(null);
        if (local != null && ((local.isAccessActive() && local.getStatus() != PaymentSubscriptionStatus.CANCELED)
                || local.isWinbackRestorePending()))
            throw new IllegalArgumentException("A assinatura anterior precisa terminar antes de uma nova contratação.");
        if (attempts.findFirstByStoreIdAndStatusInOrderByCreatedAtDesc(storeId,
                EnumSet.of(PaymentAttemptStatus.CREATING, PaymentAttemptStatus.UNKNOWN)).isPresent())
            throw new IllegalArgumentException("A tentativa anterior ainda precisa ser conciliada. Contate o suporte.");
        if (local != null && local.getStatus() == PaymentSubscriptionStatus.PENDING) {
            if (coupons!=null && !Objects.equals(coupons.reservedCode(local.getExternalReference()),code))
                throw new IllegalArgumentException("Já existe um checkout aberto com outro cupom. Retome o pagamento anterior.");
            if (local.getPlan() == plan && local.getProvider() == gateway.provider()
                    && local.getProviderEnvironment() == gateway.environment()
                    && local.getCheckoutUrl() != null && !local.getCheckoutUrl().isBlank())
                return new Reservation(store, local.getExternalReference(), local.getCheckoutUrl());
            PendingCheckoutReplacement.record(local, attempts);
        }
        if (local != null && local.getProviderSubscriptionId() != null && local.getStatus() != PaymentSubscriptionStatus.CANCELED)
            throw new IllegalArgumentException("Cancele a assinatura anterior antes de iniciar outra.");
        String reference = "ncf_" + storeId + "_" + UUID.randomUUID().toString().replace("-", "");
        if (local == null) { local = new PaymentSubscription(); local.setStoreId(storeId); }
        local.setProvider(gateway.provider()); local.setProviderEnvironment(gateway.environment());
        local.setProviderSubscriptionId(null); local.setProviderCheckoutId(null); local.setProviderCustomerId(null);
        local.setProviderPriceId(gateway.priceId(store, plan)); local.setPlan(plan);
        local.setExternalReference(reference); local.setCountryCode(store.getStoreCountryCode());
        local.setCurrency(gateway.currency(store)); local.setAmountValue(gateway.amount(store, plan));
        local.setStatus(PaymentSubscriptionStatus.PENDING); local.setProviderStatus("pending");
        local.setPendingStartedAt(Instant.now()); local.setCheckoutUrl(null); local.setPayerEmail(null);
        local.setPayerName(null);
        local.setAccessActive(false); local.setLastPaymentId(null); local.setLastPaymentStatus(null);
        local.setLastError(null); local.setTechnicalError(null); local.setNextPaymentAt(null);
        local.setCurrentPeriodStart(null); local.setCurrentPeriodEnd(null); local.setGraceUntil(null);
        local.setCancellationEffectiveAt(null); local.setCancellationPending(false); local.clearUpgrade();
        local.applyWinbackCoupon(null, null, null); local.captureAnalytics(); local.setAnalyticsFirstPaymentId(null);
        subscriptions.saveAndFlush(local);
        if (promotion!=null) coupons.reserve(promotion,store,reference);
        PaymentAttempt attempt = new PaymentAttempt(); attempt.setStoreId(storeId);
        attempt.setProvider(gateway.provider()); attempt.setEnvironment(gateway.environment());
        attempt.setCountryCode(store.getStoreCountryCode()); attempt.setPlan(plan); attempt.setCurrency(local.getCurrency());
        attempt.setAmountValue(local.getAmountValue()); attempt.setExternalReference(reference);
        attempt.setCheckoutTokenHash(hash(reference)); attempt.setStatus(PaymentAttemptStatus.CREATING);
        attempt.setExpiresAt(Instant.now().plus(24, ChronoUnit.HOURS)); attempts.saveAndFlush(attempt);
        return new Reservation(store, reference, null);
    }
    private PaymentSubscription current(Long storeId, String reference) {
        stores.findActiveByStoreIdForUpdate(storeId).orElseThrow();
        PaymentSubscription local = subscriptions.findByExternalReference(reference).orElseThrow();
        if (local.getProvider() != gateway.provider()) throw new IllegalArgumentException("Tentativa pertence a outro gateway.");
        return local;
    }
    private static String hash(String value) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception ex) { throw new IllegalStateException(ex); } }
    private record Reservation(Store store, String reference, String checkoutUrl) { }
}
