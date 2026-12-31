package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Paid;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Baixa do resgate a partir do pedido (etapa 2b): associa pedido↔reserva pelo cupom
 * (código ou coupon_id) e chama o settlement com evidência relaxada
 * (cupom + e-mail/comprador + valor + paid_at). Divergência vira REVIEW, nunca baixa
 * automática. Cancelamento/void aposenta o cupom e libera o hold após a janela de graça.
 * Pagamento tardio só baixa se o pedido nasceu dentro da validade e dentro da janela tardia.
 */
final class CashbackCheckoutSettlementService {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackCheckoutSettlementService.class);

    interface OrderReader {
        ProviderOrder read(long store, long order, String token);
    }

    static final class Unavailable extends RuntimeException {
        Unavailable(Throwable cause) {
            super(cause);
        }
    }

    private final NuvemshopCashbackReservationStore store;
    private final NuvemshopCashbackCoupons coupons;
    private final NuvemshopCashbackCheckoutPlatform platform;
    private final CashbackRedemptionSettlement settlement;
    private final CashbackCheckoutProperties properties;
    private final OrderReader orders;
    private final Clock clock;

    CashbackCheckoutSettlementService(NuvemshopCashbackReservationStore store,
            NuvemshopCashbackCoupons coupons, NuvemshopCashbackCheckoutPlatform platform,
            CashbackRedemptionSettlement settlement, CashbackCheckoutProperties properties,
            OrderReader orders, Clock clock) {
        this.store = store;
        this.coupons = coupons;
        this.platform = platform;
        this.settlement = settlement;
        this.properties = properties;
        this.orders = orders;
        this.clock = clock;
    }

    static OrderReader nuvemshopOrders(RestClient api) {
        String url = "https://api.nuvemshop.com.br/2025-03/{store}/orders/{order}"
                + "?fields=id,store_id,status,payment_status,paid_at,created_at,currency,contact_email,"
                + "customer,discount_coupon,coupon_id,coupon,total_paid_by_customer";
        return (store, order, token) -> {
            try {
                var data = api.get().uri(url, store, order)
                        .header("Authentication", "bearer " + token)
                        .retrieve()
                        .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                            throw new IllegalArgumentException("Redirecionamento na consulta de pedido");
                        })
                        .body(ProviderOrder.class);
                if (data == null || !Long.toString(order).equals(data.id())
                        || !Long.toString(store).equals(data.store())) {
                    throw new IllegalArgumentException("Pedido divergente");
                }
                return data;
            } catch (RestClientException | IllegalArgumentException ex) {
                throw new Unavailable(ex);
            }
        };
    }

    /** Returns the settlement outcome, or empty when the order is not a cashback redemption. */
    Optional<Outcome> onOrder(long storeId, long orderId) {
        if (!store.hasAnyReservation(storeId)) {
            return Optional.empty();
        }
        var access = coupons.access(storeId).filter(NuvemshopCashbackCoupons.Access::canReadOrders);
        if (access.isEmpty()) {
            LOG.warn("cashback.checkout.settlement_no_access store={} order={}", storeId, orderId);
            return Optional.empty();
        }
        var order = orders.read(storeId, orderId, access.get().token());
        String couponCode = order.couponCode();
        if (couponCode == null && order.couponId() == null) {
            return Optional.empty();
        }
        var found = store.findByCoupon(storeId, couponCode, order.couponId());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Key key = found.get();
        var stored = store.stored(key);
        if (stored.isEmpty()) {
            return Optional.empty();
        }
        var row = stored.get();
        String payment = order.paymentStatus() == null ? "" : order.paymentStatus();
        String status = order.status() == null ? "" : order.status();

        if ("CONSUMED".equals(row.state())) {
            if ("cancelled".equals(status) || "voided".equals(payment) || "refunded".equals(payment)
                    || "partially_refunded".equals(payment)) {
                // Refund accounting for consumed redemptions belongs to the existing refund flow.
                store.markReview(key, "REFUND_AFTER_CONSUME");
                store.audit(storeId, key.generation(), key.request(), null, "REVIEW",
                        row.reservation().terms().discount(), order.currency(), orderId);
                return Optional.of(Outcome.REVIEW);
            }
            return Optional.of(Outcome.ALREADY_SETTLED);
        }
        if (row.reservation().closed()) {
            if ("paid".equals(payment)) {
                // Paid after the hold was released: double-spend risk bounded by pilot caps.
                store.markReview(key, "PAID_AFTER_RELEASE");
                store.audit(storeId, key.generation(), key.request(), null, "REVIEW",
                        row.reservation().terms().discount(), order.currency(), orderId);
                return Optional.of(Outcome.REVIEW);
            }
            return Optional.of(Outcome.ALREADY_SETTLED);
        }

        if ("cancelled".equals(status) || "voided".equals(payment) || "abandoned".equals(payment)) {
            platform.retireCoupon(key);
            store.noteOrderClosed(key, orderId, "cancelled".equals(status) ? "CANCELLED" : "VOIDED");
            store.startGrace(key, clock.instant().plus(properties.gracePeriod()));
            store.audit(storeId, key.generation(), key.request(), null, "ORDER_CLOSED",
                    row.reservation().terms().discount(), order.currency(), orderId);
            LOG.info("cashback.checkout.order_closed store={} order={} reservation={}",
                    storeId, orderId, key.request());
            return Optional.of(Outcome.PENDING);
        }
        if (!"paid".equals(payment)) {
            if ("partially_paid".equals(payment) || "refunded".equals(payment)
                    || "partially_refunded".equals(payment)) {
                return review(storeId, key, orderId, order.currency(), "PAYMENT_DIVERGENCE", row);
            }
            store.noteOrderClosed(key, orderId, "PENDING");
            return Optional.of(Outcome.PENDING);
        }
        return settlePaid(storeId, orderId, order, key, row, couponCode);
    }

    private Optional<Outcome> settlePaid(long storeId, long orderId, ProviderOrder order, Key key,
            NuvemshopCashbackReservationStore.Stored row, String couponCode) {
        var terms = row.reservation().terms();
        Instant paidAt = parse(order.paidAt());
        Instant createdAt = parse(order.createdAt());
        BigDecimal discount = decimal(order.couponDiscount());
        BigDecimal captured = decimal(order.paidTotal());
        String email = CashbackWallet.normalizedEmail(
                order.contactEmail() != null ? order.contactEmail()
                        : order.customer() == null ? null : order.customer().email());
        String emailHash = email == null ? null : CashbackCheckoutService.emailHash(email);
        String buyer = order.customer() != null && order.customer().id() != null
                && order.customer().id().matches("[1-9][0-9]{0,18}") ? order.customer().id() : null;

        boolean buyerMatches = (buyer != null && buyer.equals(terms.buyer()))
                || (emailHash != null && emailHash.equals(row.buyerEmailHash()));
        if (!buyerMatches) {
            return review(storeId, key, orderId, order.currency(), "EMAIL_MISMATCH", row);
        }
        if (discount == null || discount.compareTo(terms.discount()) != 0
                || captured == null || captured.signum() <= 0
                || !terms.currency().getCurrencyCode().equals(order.currency())) {
            return review(storeId, key, orderId, order.currency(), "AMOUNT_MISMATCH", row);
        }
        if (paidAt == null || paidAt.isAfter(terms.expiresAt().plus(properties.latePaymentWindow()))
                || (paidAt.isAfter(terms.expiresAt())
                        && (createdAt == null || !createdAt.isBefore(terms.expiresAt())))) {
            return review(storeId, key, orderId, order.currency(), "LATE_PAYMENT", row);
        }
        Paid evidence;
        try {
            evidence = new Paid(key, Long.toString(orderId), buyer, emailHash, couponCode, order.couponId(),
                    Currency.getInstance(order.currency()), discount, captured, paidAt, createdAt);
        } catch (IllegalArgumentException ex) {
            return review(storeId, key, orderId, order.currency(), "EVIDENCE_INVALID", row);
        }
        var outcome = settlement.reconcilePaid(evidence);
        if (outcome == Outcome.CONSUMED || outcome == Outcome.ALREADY_SETTLED) {
            store.audit(storeId, key.generation(), key.request(), null, "SETTLED",
                    terms.discount(), order.currency(), orderId);
            LOG.info("cashback.checkout.settled store={} order={} reservation={} amount={}",
                    storeId, orderId, key.request(), terms.discount());
        } else if (outcome == Outcome.REVIEW) {
            return review(storeId, key, orderId, order.currency(), "SETTLEMENT_DIVERGENCE", row);
        }
        return Optional.of(outcome);
    }

    private Optional<Outcome> review(long storeId, Key key, long orderId, String currency, String reason,
            NuvemshopCashbackReservationStore.Stored row) {
        store.markReview(key, reason);
        store.audit(storeId, key.generation(), key.request(), null, "REVIEW",
                row.reservation().terms().discount(), currency, orderId);
        LOG.warn("cashback.checkout.review store={} order={} reservation={} reason={}",
                storeId, orderId, key.request(), reason);
        return Optional.of(Outcome.REVIEW);
    }

    private static Instant parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2"))
                    .toInstant().truncatedTo(ChronoUnit.MICROS);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static BigDecimal decimal(String value) {
        if (value == null || !value.matches("[0-9]{1,15}(\\.[0-9]{1,8})?")) {
            return null;
        }
        return new BigDecimal(value);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Customer(String id, String email) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProviderOrder(String id, @JsonProperty("store_id") String store, String status,
            @JsonProperty("payment_status") String paymentStatus,
            @JsonProperty("paid_at") String paidAt, @JsonProperty("created_at") String createdAt,
            String currency, @JsonProperty("contact_email") String contactEmail, Customer customer,
            @JsonProperty("discount_coupon") String couponDiscount,
            @JsonProperty("coupon_id") String couponId, JsonNode coupon,
            @JsonProperty("total_paid_by_customer") String paidTotal) {

        /** Coupon code from the order payload, whose shape (object/array) the drill must confirm. */
        String couponCode() {
            if (coupon == null || coupon.isNull()) {
                return null;
            }
            JsonNode node = coupon.isArray() ? (coupon.isEmpty() ? null : coupon.get(0)) : coupon;
            if (node == null) {
                return null;
            }
            if (node.isTextual()) {
                return node.asText();
            }
            String code = node.path("code").asText(null);
            return code == null || code.isBlank() ? null : code;
        }
    }
}
