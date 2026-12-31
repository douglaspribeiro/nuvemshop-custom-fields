package br.com.nuvemcustomfields.cashback;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.net.URI;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public checkout API (etapa 2b). No cookies/credentials: identity is the checkout email plus
 * pilot caps and rate limiting (spike 2a). CORS is restricted to configured store/checkout
 * origins; responses are uniform and never log coupon codes or emails.
 */
@RestController
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.webhooks.enabled"}, havingValue = "true")
class CashbackCheckoutController {
    private final CashbackCheckoutService service;
    private final CashbackCheckoutProperties properties;
    private final CashbackCheckoutRateLimiter rateLimiter;

    CashbackCheckoutController(CashbackCheckoutService service, CashbackCheckoutProperties properties,
            CashbackCheckoutRateLimiter rateLimiter) {
        this.service = service;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
    }

    record QuoteRequest(Long storeId, String email, String customerId, String cartId, String sessionId,
            String currency, String eligibleBase) {}

    record ApplyRequest(Long storeId, String quoteId, String requestId, String email, String cartId,
            String sessionId, String currency, String eligibleBase, Boolean existingCouponPresent,
            Boolean replaceConfirmed) {}

    record ReservationRequest(Long storeId, String reservationId, String email, Boolean applied) {}

    @RequestMapping(value = {"/cashback/checkout/quote", "/cashback/checkout/apply",
            "/cashback/checkout/remove", "/cashback/checkout/confirm"}, method = RequestMethod.OPTIONS)
    ResponseEntity<Void> preflight(HttpServletRequest request) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || !originAllowed(origin)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.noContent().headers(cors(origin)).build();
    }

    @PostMapping("/cashback/checkout/quote")
    ResponseEntity<Map<String, Object>> quote(@RequestBody(required = false) QuoteRequest body, HttpServletRequest request) {
        var rejected = guard(request, body == null ? null : body.storeId(), body == null ? null : body.email());
        if (rejected != null) {
            return rejected;
        }
        try {
            var result = service.quote(body.storeId(), body.email(), body.customerId(),
                    ref(body.cartId()), ref(body.sessionId()), body.currency(), amount(body.eligibleBase()));
            var payload = new LinkedHashMap<String, Object>();
            payload.put("status", result.available() ? "available" : "unavailable");
            payload.put("quoteId", result.quoteId() == null ? null : result.quoteId().toString());
            payload.put("currency", result.currency());
            payload.put("available", plain(result.availableAmount()));
            payload.put("applicable", plain(result.applicable()));
            payload.put("remaining", plain(result.remaining()));
            payload.put("availableMinor", minor(result.availableAmount(), result.currency()));
            payload.put("applicableMinor", minor(result.applicable(), result.currency()));
            payload.put("remainingMinor", minor(result.remaining(), result.currency()));
            payload.put("expiresAt", result.expiresAt() == null ? null : result.expiresAt().toString());
            payload.put("widgetColor", result.widgetColor());
            return ok(request, payload);
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException ex) {
            return unavailable(request);
        }
    }

    @PostMapping("/cashback/checkout/apply")
    ResponseEntity<Map<String, Object>> apply(@RequestBody(required = false) ApplyRequest body, HttpServletRequest request) {
        var rejected = guard(request, body == null ? null : body.storeId(), body == null ? null : body.email());
        if (rejected != null) {
            return rejected;
        }
        try {
            var result = service.apply(body.storeId(), uuid(body.quoteId()), uuid(body.requestId()), body.email(),
                    ref(body.cartId()), ref(body.sessionId()), body.currency(), amount(body.eligibleBase()),
                    Boolean.TRUE.equals(body.existingCouponPresent()),
                    Boolean.TRUE.equals(body.replaceConfirmed()));
            var payload = new LinkedHashMap<String, Object>();
            payload.put("status", result.status());
            payload.put("reservationId", result.reservationId() == null ? null : result.reservationId().toString());
            // The code is returned once over HTTPS for coupon:add; it is never logged or audited.
            payload.put("couponCode", result.couponCode());
            payload.put("discount", plain(result.discount()));
            payload.put("discountMinor", minor(result.discount(), result.currency()));
            payload.put("currency", result.currency());
            payload.put("expiresAt", result.expiresAt() == null ? null : result.expiresAt().toString());
            return ok(request, payload);
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException ex) {
            return unavailable(request);
        }
    }

    @PostMapping("/cashback/checkout/remove")
    ResponseEntity<Map<String, Object>> remove(@RequestBody(required = false) ReservationRequest body, HttpServletRequest request) {
        var rejected = guard(request, body == null ? null : body.storeId(), body == null ? null : body.email());
        if (rejected != null) {
            return rejected;
        }
        try {
            return reservation(request, service.remove(body.storeId(), uuid(body.reservationId()), body.email()));
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException ex) {
            return unavailable(request);
        }
    }

    @PostMapping("/cashback/checkout/confirm")
    ResponseEntity<Map<String, Object>> confirm(@RequestBody(required = false) ReservationRequest body, HttpServletRequest request) {
        var rejected = guard(request, body == null ? null : body.storeId(), body == null ? null : body.email());
        if (rejected != null) {
            return rejected;
        }
        try {
            return reservation(request, service.confirm(body.storeId(), uuid(body.reservationId()), body.email(),
                    Boolean.TRUE.equals(body.applied())));
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException ex) {
            return unavailable(request);
        }
    }

    private ResponseEntity<Map<String, Object>> reservation(HttpServletRequest request,
            CashbackCheckoutService.ReservationResult result) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("status", result.status());
        payload.put("reservationId", result.reservationId() == null ? null : result.reservationId().toString());
        payload.put("releaseAfter", result.releaseAfter() == null ? null : result.releaseAfter().toString());
        return ok(request, payload);
    }

    /** Origin, shape and rate-limit guard. Returns null when the request may proceed. */
    private ResponseEntity<Map<String, Object>> guard(HttpServletRequest request, Long storeId, String email) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin != null && !originAllowed(origin)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                    .body(Map.of("status", "unavailable"));
        }
        if (storeId == null || storeId <= 0 || email == null || email.length() > 254) {
            return unavailable(request);
        }
        String normalized = CashbackWallet.normalizedEmail(email);
        String key = CashbackCheckoutService.emailHash(storeId + ":"
                + (normalized == null ? "invalid" : CashbackCheckoutService.emailHash(normalized))
                + ":" + request.getRemoteAddr());
        if (!rateLimiter.tryAcquire(key)) {
            var response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .cacheControl(CacheControl.noStore()).header(HttpHeaders.RETRY_AFTER, "60");
            if (origin != null) {
                response.headers(cors(origin));
            }
            return response.body(Map.of("status", "rate_limited"));
        }
        return null;
    }

    private boolean originAllowed(String origin) {
        URI uri;
        try {
            uri = URI.create(origin);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            return false;
        }
        String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
        for (String allowed : properties.allowedOrigins()) {
            if (allowed.equalsIgnoreCase(origin)) {
                return true;
            }
            if (allowed.startsWith("https://*.")) {
                String suffix = allowed.substring("https://*.".length()).toLowerCase(java.util.Locale.ROOT);
                if (host.endsWith("." + suffix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private HttpHeaders cors(String origin) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
        headers.set(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "POST, OPTIONS");
        headers.set(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, "Content-Type");
        headers.set(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "600");
        headers.add(HttpHeaders.VARY, HttpHeaders.ORIGIN);
        return headers;
    }

    private ResponseEntity<Map<String, Object>> ok(HttpServletRequest request, Map<String, Object> payload) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin != null && originAllowed(origin)) {
            response.headers(cors(origin));
        }
        return response.body(payload);
    }

    private ResponseEntity<Map<String, Object>> unavailable(HttpServletRequest request) {
        return ok(request, Map.of("status", "unavailable"));
    }

    private static String ref(String value) {
        return value == null || value.isBlank() || value.length() > 512 ? null : value.strip();
    }

    private static UUID uuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static BigDecimal amount(String value) {
        if (value == null || !value.strip().matches("[0-9]{1,15}(\\.[0-9]{1,4})?")) {
            return null;
        }
        return new BigDecimal(value.strip());
    }

    private static String plain(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    private static String minor(BigDecimal value, String currencyCode) {
        if (value == null || currencyCode == null) {
            return null;
        }
        try {
            int digits = Math.max(0, Currency.getInstance(currencyCode).getDefaultFractionDigits());
            return value.movePointRight(digits).toBigInteger().toString();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
