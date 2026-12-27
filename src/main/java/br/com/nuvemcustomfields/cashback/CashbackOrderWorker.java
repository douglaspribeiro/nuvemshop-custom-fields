package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Claim;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Snapshot;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Evidence;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Item;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Promotion;
import br.com.nuvemcustomfields.cashback.CashbackPaidOrder.Review;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

final class CashbackOrderWorker {
    private static final String ORDER_URL = "https://api.nuvemshop.com.br/2025-03/{store}/orders/{order}"
            + "?fields=id,store_id,status,payment_status,updated_at,paid_at";
    private static final String CREDIT_FIELDS = ",customer,currency,products,subtotal,total,total_paid_by_customer,"
            + "total_paid_by_customer_including_fees,shipping_cost_customer,discount,discount_gateway,discount_coupon,"
            + "coupon_id,coupon,promotional_discount";
    private static final String REFUND_URL = "https://api.nuvemshop.com.br/2025-03/{store}/orders/{order}/history/values";
    private static final Set<String> ORDER_STATUSES = Set.of("open", "closed", "cancelled");
    private static final Set<String> PAYMENT_STATUSES = Set.of("authorized", "pending", "paid", "partially_paid",
            "abandoned", "refunded", "partially_refunded", "voided");

    private final CashbackOrderQueue queue;
    private final CashbackOAuth oauth;
    private final RestClient api;
    private final Clock clock;
    private final boolean creditsEnabled;

    CashbackOrderWorker(CashbackOrderQueue queue, CashbackOAuth oauth, RestClient api, Clock clock, boolean creditsEnabled) {
        this.queue = queue;
        this.oauth = oauth;
        this.api = api;
        this.clock = clock;
        this.creditsEnabled = creditsEnabled;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    public void processNext() {
        queue.claim().ifPresent(this::process);
    }

    private void process(Claim job) {
        var credential = queue.credential(job);
        if (credential.isEmpty()) {
            queue.finish(job, null, new Failure("OLD_INSTALLATION", false, null));
            return;
        }
        var access = credential.get();
        Instant resume = access.pauseUntil(clock.instant());
        if (resume != null) {
            queue.defer(job, resume);
            return;
        }
        String token;
        try {
            token = oauth.orderCredential(job.store(), access.ciphertext());
        } catch (IllegalStateException ex) {
            queue.finish(job, null, new Failure("TOKEN_UNAVAILABLE", false, null));
            return;
        }

        Reading reading;
        try {
            reading = readOrder(job, token, access.canReadCustomers());
            if (reading.credit() instanceof CashbackRefundEvidence refund
                    && CashbackRefundEvidence.requiresHistory(reading.snapshot())) {
                // A pause or revocation may have arrived while the order request was in flight.
                var current = queue.credential(job);
                if (current.isEmpty()) {
                    queue.finish(job, null, new Failure("OLD_INSTALLATION", false, null));
                    return;
                }
                Instant pause = current.get().pauseUntil(clock.instant());
                if (pause != null) {
                    queue.defer(job, pause);
                    return;
                }
                reading = new Reading(reading.snapshot(), readRefund(job, token, refund.currencyCode()));
            }
        } catch (RestClientResponseException ex) {
            queue.finish(job, null, providerFailure(ex, clock.instant()));
            return;
        } catch (RestClientException ex) {
            queue.finish(job, null, new Failure("ORDER_UNAVAILABLE", true, null));
            return;
        } catch (IllegalArgumentException | DateTimeParseException | HttpMessageConversionException ex) {
            queue.finish(job, null, new Failure("INVALID_ORDER", true, null));
            return;
        }
        if (creditsEnabled) {
            queue.finish(job, reading.snapshot(), null, reading.credit());
        } else {
            queue.finish(job, reading.snapshot(), null);
        }
    }

    private Reading readOrder(Claim job, String token, boolean canReadCustomers) {
        String url = ORDER_URL;
        if (creditsEnabled) {
            url += canReadCustomers ? CREDIT_FIELDS : ",currency";
        }
        var data = api.get().uri(url, job.store(), job.order())
                .header("Authentication", "bearer " + token)
                .retrieve()
                .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                    throw new IllegalArgumentException("Redirecionamento na consulta de pedido");
                })
                .body(ProviderOrder.class);
        if (data == null || !Long.toString(job.order()).equals(data.id())
                || !Long.toString(job.store()).equals(data.store())) {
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
        return new Reading(snapshot, canReadCustomers ? data.credit() : Review.CREDIT_CUSTOMER_SCOPE_MISSING);
    }

    private CashbackRefundEvidence readRefund(Claim job, String token, String currency) {
        try {
            var entries = api.get().uri(REFUND_URL, job.store(), job.order())
                    .header("Authentication", "bearer " + token)
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new IllegalArgumentException("Redirecionamento no histórico de pedido");
                    })
                    .body(new ParameterizedTypeReference<List<CashbackRefundEvidence.Entry>>() {});
            return new CashbackRefundEvidence(currency, entries);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status != 401 && status != 403 && status != 404) {
                throw ex;
            }
            return new CashbackRefundEvidence(currency, List.of());
        }
    }

    static Instant parseTimestamp(String value) {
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

    private record Reading(Snapshot snapshot, Evidence credit) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Customer(String id) {}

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

        Evidence credit() {
            return CashbackPaidOrder.evidence(customer == null ? null : customer.id(), currency, products, subtotal,
                    total, paidTotal, paidWithFees, shipping, discount, gatewayDiscount, couponDiscount, couponId,
                    coupon, promotion);
        }
    }
}
