package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCalculation.Amounts;
import br.com.nuvemcustomfields.cashback.CashbackCalculation.Redemption;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Merchandise;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Order;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

final class NuvemshopCashbackOrders implements CashbackOrderSource {
    private static final String ORDER_URL = "https://api.nuvemshop.com.br/2025-03/{store}/orders/{order}"
            + "?fields=id,store_id,status,payment_status,updated_at,paid_at";
    private static final String CREDIT_FIELDS = ",customer,currency,products,subtotal,total,total_paid_by_customer,"
            + "total_paid_by_customer_including_fees,shipping_cost_customer,discount,discount_gateway,discount_coupon,"
            + "coupon_id,coupon,promotional_discount";
    private static final String REFUND_URL = "https://api.nuvemshop.com.br/2025-03/{store}/orders/{order}/history/values";
    private static final Set<String> ORDER_STATUSES = Set.of("open", "closed", "cancelled");
    private static final Set<String> PAYMENT_STATUSES = Set.of("authorized", "pending", "paid", "partially_paid",
            "abandoned", "refunded", "partially_refunded", "voided");

    private final CashbackOAuth oauth;
    private final RestClient api;
    private final Clock clock;
    private final JdbcTemplate db;

    NuvemshopCashbackOrders(CashbackOAuth oauth, RestClient api, Clock clock) {
        this(oauth, api, clock, null);
    }

    NuvemshopCashbackOrders(CashbackOAuth oauth, RestClient api, Clock clock, JdbcTemplate db) {
        this.oauth = oauth;
        this.api = api;
        this.clock = clock;
        this.db = db;
    }

    /** True only when the order coupon is one of our cashback redemption coupons for this store. */
    private boolean cashbackCoupon(long store, String couponId) {
        if (db == null || couponId == null || couponId.isBlank()) {
            return false;
        }
        return !db.query("""
                SELECT 1 FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND coupon_provider_id = ?
                    AND checkout_cart IS NOT NULL
                LIMIT 1
                """, (row, index) -> true, oauth.clientId(), store, couponId).isEmpty();
    }

    static Order reference(String app, long store, long order) {
        return new Order(new Shop(Kind.NUVEMSHOP, app, Long.toString(store)), Long.toString(order));
    }

    static long legacyId(String reference) {
        if (!reference.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Identificador Nuvemshop inválido");
        }
        return Long.parseLong(reference);
    }

    @Override
    public OrderSession open(Claim job, String protectedCredential) {
        var order = reference(oauth.clientId(), job.store(), job.order());
        var token = oauth.orderCredential(job.store(), protectedCredential);
        return new OrderSession() {
            @Override
            public Reading read(boolean assessCredit, boolean canReadCustomers) {
                return translate(() -> readOrder(order, token, assessCredit, canReadCustomers));
            }

            @Override
            public CashbackRefundEvidence refunds(String currency) {
                return translate(() -> readRefund(order, token, currency));
            }
        };
    }

    private <T> T translate(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (RestClientResponseException ex) {
            throw new Unavailable(providerFailure(ex, clock.instant()), ex);
        } catch (RestClientException ex) {
            throw new Unavailable(new Failure("ORDER_UNAVAILABLE", true, null), ex);
        } catch (IllegalArgumentException | DateTimeParseException | HttpMessageConversionException ex) {
            throw new Unavailable(new Failure("INVALID_ORDER", true, null), ex);
        }
    }

    private Reading readOrder(Order order, String token, boolean creditsEnabled, boolean canReadCustomers) {
        String url = ORDER_URL;
        if (creditsEnabled) {
            url += canReadCustomers ? CREDIT_FIELDS : ",currency";
        }
        var data = api.get().uri(url, order.shop().externalId(), order.externalId())
                .header("Authentication", "bearer " + token)
                .retrieve()
                .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                    throw new IllegalArgumentException("Redirecionamento na consulta de pedido");
                })
                .body(ProviderOrder.class);
        if (data == null || !order.externalId().equals(data.id())
                || !order.shop().externalId().equals(data.store())) {
            throw new IllegalArgumentException("Pedido divergente");
        }
        String status = data.status();
        String payment = data.paymentStatus();
        if (status == null || payment == null || data.updatedAt() == null
                || !ORDER_STATUSES.contains(status) || !PAYMENT_STATUSES.contains(payment)) {
            throw new IllegalArgumentException("Estado de pedido inválido");
        }
        boolean hasPaidAt = data.paidAt() != null && !data.paidAt().isEmpty();
        if ("paid".equals(payment) && !hasPaidAt) {
            throw new IllegalArgumentException("Pagamento sem data");
        }
        var snapshot = new Snapshot(parseTimestamp(data.updatedAt()), status, payment,
                hasPaidAt ? parseTimestamp(data.paidAt()) : null);
        if (creditsEnabled && CashbackRefundEvidence.applies(snapshot)) {
            return new Reading(snapshot, new CashbackRefundEvidence(data.currency(), List.of()));
        }
        if (!creditsEnabled || !CashbackCalculation.confirmedPayment(snapshot)) {
            return new Reading(snapshot, null);
        }
        return new Reading(snapshot, canReadCustomers ? data.credit(cashbackCoupon(jobStore(order), data.couponId()))
                : Review.CREDIT_CUSTOMER_SCOPE_MISSING);
    }

    private static long jobStore(Order order) {
        return Long.parseLong(order.shop().externalId());
    }

    private CashbackRefundEvidence readRefund(Order order, String token, String currency) {
        try {
            var entries = api.get().uri(REFUND_URL, order.shop().externalId(), order.externalId())
                    .header("Authentication", "bearer " + token)
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new IllegalArgumentException("Redirecionamento no histórico de pedido");
                    })
                    .body(new ParameterizedTypeReference<List<HistoryEntry>>() {});
            return new CashbackRefundEvidence(currency, entries == null ? null
                    : entries.stream().map(entry -> entry == null ? null : entry.evidence()).toList());
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status != 401 && status != 403 && status != 404) {
                throw ex;
            }
            return new CashbackRefundEvidence(currency, List.of());
        }
    }

    private static Instant parseTimestamp(String value) {
        return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2"))
                .toInstant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Failure providerFailure(RestClientResponseException ex, Instant now) {
        int status = ex.getStatusCode().value();
        if (status == 429) {
            return new Failure("RATE_LIMIT", true, providerDelay(now, ex.getResponseHeaders()));
        }
        boolean retryable = status == 404 || status == 408 || status >= 500;
        return new Failure(retryable ? "ORDER_UNAVAILABLE" : "ORDER_REJECTED", retryable, null);
    }

    static Instant providerDelay(Instant now, HttpHeaders headers) {
        if (headers == null) {
            return now;
        }
        Instant after = secondsOrDate(now, headers.getFirst(HttpHeaders.RETRY_AFTER));
        String reset = headers.getFirst("x-rate-limit-reset");
        if (reset != null && reset.strip().matches("[0-9]{1,10}")) {
            Instant bucket = now.plusMillis(Long.parseLong(reset.strip()));
            return bucket.isAfter(after) ? bucket : after;
        }
        return after;
    }

    private static Instant secondsOrDate(Instant now, String retryAfter) {
        if (retryAfter == null) {
            return now;
        }
        String value = retryAfter.strip();
        if (value.matches("[0-9]{1,10}")) {
            return now.plusSeconds(Long.parseLong(value));
        }
        try {
            Instant date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return date.isAfter(now) ? date : now;
        } catch (DateTimeParseException ignored) {
            return now;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Customer(String id, String email) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProviderOrder(String id, @JsonProperty("store_id") String store, String status,
            @JsonProperty("payment_status") String paymentStatus,
            @JsonProperty("updated_at") String updatedAt, @JsonProperty("paid_at") String paidAt,
            Customer customer, String currency, List<Item> products, String subtotal, String total,
            @JsonProperty("total_paid_by_customer") String paidTotal,
            @JsonProperty("total_paid_by_customer_including_fees") String paidWithFees,
            @JsonProperty("shipping_cost_customer") String shipping, String discount,
            @JsonProperty("discount_gateway") String gatewayDiscount, @JsonProperty("discount_coupon") String couponDiscount,
            @JsonProperty("coupon_id") String couponId, List<Object> coupon,
            @JsonProperty("promotional_discount") Promotion promotion) {

        Evidence credit(boolean cashbackCoupon) {
            return paidEvidence(customer, currency, products, subtotal,
                    total, paidTotal, paidWithFees, shipping, discount, gatewayDiscount, couponDiscount, couponId,
                    coupon, promotion, cashbackCoupon);
        }
    }
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record HistoryEntry(String status, @JsonProperty("total_paid_diff") String paidDiff,
            @JsonProperty("closed_at") String closedAt) {
        CashbackRefundEvidence.Entry evidence() {
            Instant completed = null;
            if ("PAID".equals(status) && closedAt != null) {
                try {
                    completed = parseTimestamp(closedAt);
                } catch (DateTimeParseException ignored) {
                    // A malformed timestamp cannot substantiate a confirmed payment or refund.
                }
            }
            return new CashbackRefundEvidence.Entry(status, paidDiff, completed);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Item(String price, String quantity) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Promotion(@JsonProperty("total_discount_amount") String total, List<Object> contents,
            @JsonProperty("promotions_applied") List<Object> applied) {}

    private static Evidence paidEvidence(Customer customer, String currencyCode, List<Item> products,
            String subtotal, String total, String paidTotal, String paidWithFees, String shipping,
            String discount, String gatewayDiscount, String couponDiscount, String couponId,
            List<Object> coupon, Promotion promotion, boolean cashbackCoupon) {
        long buyer;
        try {
            buyer = Long.parseLong(customer == null ? null : customer.id());
        } catch (NumberFormatException ex) {
            return Review.CREDIT_CUSTOMER_UNVERIFIED;
        }
        if (buyer <= 0) {
            return Review.CREDIT_CUSTOMER_UNVERIFIED;
        }
        try {
            // Cupom de resgate de cashback da própria loja é atribuível: a
            // concessão segue a configuração do lojista (padrão sim). Qualquer
            // outro cupom/promoção continua sem atribuição e vai para revisão.
            boolean couponUsed = couponId != null || !emptyArray(coupon)
                    || decimal(couponDiscount).signum() != 0;
            if ((couponUsed && !cashbackCoupon) || !noPromotion(promotion)) {
                return Review.CREDIT_DISCOUNT_UNATTRIBUTED;
            }
            BigDecimal productsBeforeDiscount = itemTotal(products);
            BigDecimal orderDiscount = decimal(discount);
            BigDecimal attributedDiscount = decimal(gatewayDiscount)
                    .add(cashbackCoupon ? decimal(couponDiscount) : BigDecimal.ZERO);
            if (productsBeforeDiscount.compareTo(decimal(subtotal)) != 0
                    || orderDiscount.compareTo(attributedDiscount) != 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }

            var currency = Currency.getInstance(currencyCode == null ? "" : currencyCode);
            var paid = CashbackCalculation.money(decimal(paidTotal), currency);
            var freight = CashbackCalculation.money(decimal(shipping), currency);
            var expectedPaid = productsBeforeDiscount.subtract(orderDiscount).add(freight);
            if (paid.compareTo(decimal(total)) != 0 || paid.compareTo(expectedPaid) != 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }
            var charged = paidWithFees == null ? paid : CashbackCalculation.money(decimal(paidWithFees), currency);
            if (charged.compareTo(paid) < 0) {
                return Review.CREDIT_AMOUNTS_UNRECONCILED;
            }
            var amounts = new Amounts(currency, productsBeforeDiscount, orderDiscount, freight,
                    charged.subtract(paid), cashbackCoupon ? Redemption.CASHBACK_USED : Redemption.NONE_CONFIRMED);
            return new Merchandise(buyer, amounts, CashbackWallet.normalizedEmail(customer.email()));
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return Review.CREDIT_AMOUNTS_UNRECONCILED;
        }
    }

    private static BigDecimal itemTotal(List<Item> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Pedido sem produtos");
        }
        var total = BigDecimal.ZERO;
        for (Item item : items) {
            int quantity = item == null ? 0 : Integer.parseInt(item.quantity());
            if (quantity <= 0) {
                throw new IllegalArgumentException("Quantidade de produto inválida");
            }
            total = total.add(decimal(item.price()).multiply(BigDecimal.valueOf(quantity)));
        }
        return total;
    }

    private static boolean noPromotion(Promotion promotion) {
        return promotion != null && decimal(promotion.total()).signum() == 0
                && emptyArray(promotion.contents()) && emptyArray(promotion.applied());
    }

    private static boolean emptyArray(List<?> value) {
        return value != null && value.isEmpty();
    }

    private static BigDecimal decimal(String value) {
        if (value == null || !value.matches("[0-9]{1,15}(\\.[0-9]{1,8})?")) {
            throw new IllegalArgumentException("Valor monetário ausente ou inválido");
        }
        return new BigDecimal(value);
    }
}
