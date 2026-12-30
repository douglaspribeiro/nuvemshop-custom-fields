package br.com.nuvemcustomfields.payment;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;

import java.math.BigDecimal;
import java.util.Optional;

public interface PaymentGateway {
    PaymentProviderType provider();
    boolean configured();
    default boolean operational() { return configured(); }
    default void validateCatalog(br.com.nuvemcustomfields.entity.PaymentCatalogPrice price) { }
    boolean supports(Store store);
    BigDecimal amount(PlanType plan);
    default BigDecimal amount(Store store, PlanType plan) { return amount(plan); }
    default String currency(Store store) { return "BRL"; }
    default String priceId(Store store, PlanType plan) { return null; }
    default PaymentEnvironment environment() { return PaymentEnvironment.PRODUCTION; }
    GatewayCheckout createCheckout(Store store, PlanType plan, String externalReference, String returnUrl);
    GatewaySubscription getSubscription(String subscriptionId);
    default String paymentMethodPortal(String customerId, String returnUrl) {
        throw new UnsupportedOperationException("Portal de pagamento indisponível.");
    }
    default boolean planAvailable(Store store, PlanType plan) {
        return configured() && supports(store) && plan != null && plan.isBillable()
                && amount(store, plan) != null && amount(store, plan).signum() > 0;
    }
    default void changeSubscriptionPlan(String subscriptionId, Store store, PlanType plan) {
        throw new UnsupportedOperationException("Alteração de assinatura indisponível para este provedor.");
    }
    Optional<GatewayInvoice> getLatestInvoice(String subscriptionId);
    GatewayInvoice getInvoice(String invoiceId);
    /** Read-only history. Missing capabilities must be shown as coverage gaps. */
    default java.util.List<com.fasterxml.jackson.databind.JsonNode> financialHistory(String subscriptionId) {
        throw new UnsupportedOperationException("Histórico automático indisponível; importe relatório documentado.");
    }
    default java.util.List<com.fasterxml.jackson.databind.JsonNode> financialPayouts() { return java.util.List.of(); }
    void cancel(String subscriptionId);
    default void cancelImmediately(String subscriptionId) { cancel(subscriptionId); }
    void cancelCheckout(String checkoutResourceId);
    GatewayNotification verifyNotification(String body, String signature, String requestId, String dataId);
}
