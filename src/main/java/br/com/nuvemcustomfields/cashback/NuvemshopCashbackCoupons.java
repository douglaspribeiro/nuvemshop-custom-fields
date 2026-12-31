package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.CouponUnavailable;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Nuvemshop coupon provider (etapa 2b, best-effort per spike 2a): absolute single-use coupon per
 * reservation, long secret code derived by HMAC from the reservation key (idempotent retries
 * recreate/lookup the same code), short validity, no combination with other discounts.
 * The coupon code and the access token are never logged.
 */
final class NuvemshopCashbackCoupons {
    private static final Logger LOG = LoggerFactory.getLogger(NuvemshopCashbackCoupons.class);
    private static final String COUPONS = "https://api.nuvemshop.com.br/2025-03/{store}/coupons";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);

    private final JdbcTemplate db;
    private final CashbackOAuth oauth;
    private final RestClient api;
    private final String codeSecret;

    NuvemshopCashbackCoupons(JdbcTemplate db, CashbackOAuth oauth, RestClient api, String codeSecret) {
        this.db = db;
        this.oauth = oauth;
        this.api = api;
        this.codeSecret = codeSecret;
    }

    record Access(String token, String scopes, long generation) {
        boolean canWriteCoupons() {
            return List.of(scopes.split(",")).contains("write_coupons");
        }

        boolean canReadOrders() {
            return CashbackOrderQueue.canReadOrders(scopes);
        }
    }

    record Coupon(String id, String code, boolean valid, int used, String type, BigDecimal value,
            Integer maxUses) {
        boolean matches(Terms terms, String expectedCode) {
            return expectedCode.equals(code) && "absolute".equals(type) && value != null
                    && value.compareTo(terms.discount()) == 0 && maxUses != null && maxUses == 1;
        }
    }

    enum Retirement { RETIRED, NOT_FOUND, UNKNOWN }

    /** Current installation credential for the store, or empty when revoked/absent. */
    Optional<Access> access(long store) {
        return db.query("""
                SELECT token_ciphertext, scopes, generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND revoked_at IS NULL
                """, (row, index) -> new Access(oauth.orderCredential(store, row.getString("token_ciphertext")),
                        row.getString("scopes"), row.getLong("generation")),
                oauth.clientId(), store).stream().findFirst();
    }

    /** Deterministic secret code: retries and reconciliation always address the same coupon. */
    String codeFor(Key key) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(codeSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String input = oauth.clientId() + ":" + key.shop().externalId() + ":" + key.generation()
                    + ":" + key.request();
            byte[] digest = mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
            // 26 chars of base32-ish alphabet from 16 bytes: long, unguessable, alphanumeric.
            String encoded = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(java.util.Arrays.copyOf(digest, 19))
                    .replace("-", "K").replace("_", "Z").toUpperCase(java.util.Locale.ROOT);
            return "CB" + encoded;
        } catch (Exception ex) {
            throw new IllegalStateException("Código de cupom indisponível", ex);
        }
    }

    /**
     * Idempotent issuance: lookup first (retry after an uncertain create), create when absent,
     * and on a duplicate-code rejection lookup again. Any doubt is CouponUnavailable (PENDING),
     * never a definitive failure, because absence cannot be proven on this API.
     */
    Coupon issue(long store, Key key, Terms terms) {
        String code = codeFor(key);
        var existing = lookup(store, code);
        if (existing.isPresent()) {
            return requireUsable(store, existing.get(), terms, code);
        }
        try {
            var created = create(store, code, terms);
            return requireUsable(store, created, terms, code);
        } catch (CouponUnavailable unavailable) {
            // Uncertain create (timeout/duplicate/5xx): the coupon may exist now.
            var found = lookup(store, code);
            if (found.isPresent()) {
                return requireUsable(store, found.get(), terms, code);
            }
            throw unavailable;
        }
    }

    private Coupon requireUsable(long store, Coupon coupon, Terms terms, String code) {
        if (!coupon.matches(terms, code) || !coupon.valid() || coupon.used() > 0) {
            // Divergent, retired or already-used coupon: never debit/release on this signal alone.
            LOG.warn("cashback.checkout.coupon_divergent store={} valid={} used={}",
                    store, coupon.valid(), coupon.used());
            throw new CouponUnavailable();
        }
        return coupon;
    }

    Coupon create(long store, String code, Terms terms) {
        var access = requireCouponAccess(store);
        // Platform expiry is date+time (minute granularity, store/UTC timezone unproven in the
        // spike drill); add a small slack and let our own clock govern the hold.
        Instant platformExpiry = terms.expiresAt().plusSeconds(120);
        var body = new CreateCoupon(code, "absolute", plain(terms.discount()), true, 1,
                plain(terms.minimumBase()), DATE.format(terms.expiresAt().minusSeconds(3600)),
                DATE.format(platformExpiry), TIME.format(terms.expiresAt().minusSeconds(3600)),
                TIME.format(platformExpiry), false, false);
        try {
            var created = api.post().uri(COUPONS, store)
                    .header("Authentication", "bearer " + access.token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new CouponUnavailable();
                    })
                    .body(ProviderCoupon.class);
            if (created == null) {
                throw new CouponUnavailable();
            }
            return created.toCoupon();
        } catch (RestClientException ex) {
            throw new CouponUnavailable();
        }
    }

    Optional<Coupon> lookup(long store, String code) {
        var access = requireCouponAccess(store);
        try {
            var found = api.get().uri(COUPONS + "?q={code}", store, code)
                    .header("Authentication", "bearer " + access.token())
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new CouponUnavailable();
                    })
                    .body(new org.springframework.core.ParameterizedTypeReference<List<ProviderCoupon>>() {});
            if (found == null) {
                throw new CouponUnavailable();
            }
            return found.stream().filter(c -> c != null && code.equals(c.code()))
                    .map(ProviderCoupon::toCoupon).findFirst();
        } catch (RestClientException ex) {
            throw new CouponUnavailable();
        }
    }

    /**
     * Retires the coupon with valid=false (keeps the record for order reconciliation instead of
     * DELETE). This prevents future use; it does not prove no pending order exists.
     */
    Retirement retire(long store, String couponProviderId, String code) {
        try {
            var access = access(store).filter(Access::canWriteCoupons);
            if (access.isEmpty()) {
                return Retirement.UNKNOWN;
            }
            String id = couponProviderId;
            if (id == null && code != null) {
                var found = lookup(store, code);
                if (found.isEmpty()) {
                    return Retirement.NOT_FOUND;
                }
                id = found.get().id();
            }
            if (id == null) {
                return Retirement.UNKNOWN;
            }
            api.put().uri(COUPONS + "/{id}", store, id)
                    .header("Authentication", "bearer " + access.get().token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RetireCoupon(false))
                    .retrieve()
                    .onStatus(status -> status.value() == 404, (request, response) -> {
                        throw new NotFound();
                    })
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new CouponUnavailable();
                    })
                    .toBodilessEntity();
            return Retirement.RETIRED;
        } catch (NotFound gone) {
            return Retirement.NOT_FOUND;
        } catch (CouponUnavailable | RestClientException ex) {
            return Retirement.UNKNOWN;
        }
    }

    private Access requireCouponAccess(long store) {
        return access(store).filter(Access::canWriteCoupons).orElseThrow(CouponUnavailable::new);
    }

    private static String plain(BigDecimal value) {
        return value.toPlainString();
    }

    private static final class NotFound extends RuntimeException {}

    private record CreateCoupon(String code, String type, String value, boolean valid,
            @JsonProperty("max_uses") int maxUses, @JsonProperty("min_price") String minPrice,
            @JsonProperty("start_date") String startDate, @JsonProperty("end_date") String endDate,
            @JsonProperty("start_time") String startTime, @JsonProperty("end_time") String endTime,
            @JsonProperty("includes_shipping") boolean includesShipping,
            @JsonProperty("combines_with_other_discounts") boolean combinesWithOtherDiscounts) {}

    private record RetireCoupon(boolean valid) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProviderCoupon(String id, String code, String type, String value, Boolean valid,
            Integer used, @JsonProperty("max_uses") Integer maxUses) {
        Coupon toCoupon() {
            BigDecimal amount = null;
            try {
                amount = value == null ? null : new BigDecimal(value);
            } catch (NumberFormatException ignored) {
                // Divergent provider payload is handled as unusable by the caller.
            }
            return new Coupon(id, code, Boolean.TRUE.equals(valid), used == null ? 0 : used, type,
                    amount, maxUses);
        }
    }
}
