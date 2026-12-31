package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Intent;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Issue;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Issued;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Unknown;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Closed;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Evidence;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Pending;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Best-effort Nuvemshop adapter for the reservation/settlement core (spike 2a). The platform
 * coupon is a bearer code with no buyer/session/cart binding, so this adapter never claims
 * strong proofs: retirement returns false (hold released only after grace + reconciliation)
 * and unknown issuance stays Unknown instead of NoCoupon.
 */
final class NuvemshopCashbackCheckoutPlatform
        implements CashbackCouponReservations.Platform, CashbackRedemptionSettlement.Platform {
    private static final Logger LOG = LoggerFactory.getLogger(NuvemshopCashbackCheckoutPlatform.class);

    private final NuvemshopCashbackReservationStore store;
    private final NuvemshopCashbackCoupons coupons;
    private final CashbackCheckoutProperties properties;
    private final Clock clock;
    private final String appId;
    // Internal single-use attestations: the checkout service resolves identity server-side
    // (email + installation + generation) and hands the core an opaque proof for that intent.
    private final Map<String, Attested> attested = new ConcurrentHashMap<>();
    private final Map<Key, String> verifiedEmailHashes = new ConcurrentHashMap<>();

    private record Attested(Intent intent, String buyerEmailHash, Instant expiresAt) {}

    NuvemshopCashbackCheckoutPlatform(NuvemshopCashbackReservationStore store,
            NuvemshopCashbackCoupons coupons, CashbackCheckoutProperties properties, Clock clock,
            String appId) {
        this.store = store;
        this.coupons = coupons;
        this.properties = properties;
        this.clock = clock;
        this.appId = appId;
    }

    String attest(Intent intent, String buyerEmailHash) {
        attested.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(clock.instant()));
        String proof = UUID.randomUUID().toString();
        attested.put(proof, new Attested(intent, buyerEmailHash, clock.instant().plusSeconds(120)));
        return proof;
    }

    @Override
    public boolean supports(Shop shop) {
        if (shop.platform() != Kind.NUVEMSHOP || !appId.equals(shop.appId())) {
            return false;
        }
        long storeId;
        try {
            storeId = NuvemshopCashbackOrders.legacyId(shop.externalId());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        // Existing reservations must keep conciliating even if the store leaves the pilot
        // allowlist; new quotes/applies are gated by the service, not here.
        return coupons.access(storeId).map(NuvemshopCashbackCoupons.Access::canWriteCoupons).orElse(false);
    }

    @Override
    public Optional<Intent> verify(Shop shop, String checkoutProof) {
        var found = attested.remove(checkoutProof);
        if (found == null || found.expiresAt().isBefore(clock.instant())
                || !shop.equals(found.intent().key().shop())) {
            return Optional.empty();
        }
        if (found.buyerEmailHash() != null) {
            verifiedEmailHashes.put(found.intent().key(), found.buyerEmailHash());
        }
        return Optional.of(found.intent());
    }

    String attestedEmailHash(Key key) {
        return verifiedEmailHashes.remove(key);
    }

    @Override
    public NuvemshopCashbackReservationStore store() {
        return store;
    }

    @Override
    public Issue issue(Key key, Terms terms) {
        long storeId = NuvemshopCashbackOrders.legacyId(key.shop().externalId());
        var coupon = coupons.issue(storeId, key, terms);
        store.recordCoupon(key, coupon.id(), attestedEmailHash(key));
        return new Issued(coupon.code(), terms);
    }

    @Override
    public Issue lookup(Key key) {
        var current = store.get(key);
        if (current.isEmpty() || current.get().reservation().closed()) {
            return new Unknown();
        }
        var reservation = current.get().reservation();
        long storeId = NuvemshopCashbackOrders.legacyId(key.shop().externalId());
        String code = reservation.coupon() != null ? reservation.coupon() : coupons.codeFor(key);
        var found = coupons.lookup(storeId, code);
        if (found.isEmpty() || !found.get().matches(reservation.terms(), code)
                || !found.get().valid() || found.get().used() > 0) {
            // Absence/divergence is not proof of sealing on this API.
            return new Unknown();
        }
        store.recordCoupon(key, found.get().id(), null);
        return new Issued(code, reservation.terms());
    }

    @Override
    public boolean retire(Key key) {
        // Retire on the platform and start the grace window, but never claim the strong proof
        // the core would need to release the hold immediately.
        retireCoupon(key);
        store.startGrace(key, graceDeadline(key));
        return false;
    }

    /** Retires the platform coupon; returns the provider outcome for the job/service. */
    NuvemshopCashbackCoupons.Retirement retireCoupon(Key key) {
        long storeId = NuvemshopCashbackOrders.legacyId(key.shop().externalId());
        var stored = store.stored(key);
        String providerId = stored.map(NuvemshopCashbackReservationStore.Stored::couponProviderId).orElse(null);
        String code = stored.map(s -> s.reservation().coupon()).orElseGet(() -> coupons.codeFor(key));
        var outcome = coupons.retire(storeId, providerId, code);
        LOG.info("cashback.checkout.coupon_retire store={} generation={} reservation={} outcome={}",
                storeId, key.generation(), key.request(), outcome);
        return outcome;
    }

    Instant graceDeadline(Key key) {
        var stored = store.stored(key);
        Instant base = stored.map(s -> s.reservation().terms().expiresAt()).orElse(clock.instant());
        Instant fromExpiry = base.plus(properties.gracePeriod());
        Instant fromNow = clock.instant().plus(properties.gracePeriod());
        return fromExpiry.isAfter(fromNow) ? fromExpiry : fromNow;
    }

    @Override
    public Evidence observe(Key key) {
        var stored = store.stored(key);
        if (stored.isEmpty()) {
            return new Pending();
        }
        var row = stored.get();
        if (row.reservation().closed()) {
            return new Closed(key, row.reservation().coupon());
        }
        Instant now = clock.instant();
        boolean orderClosedEarly = "CANCELLED".equals(row.linkedOrderState())
                || "VOIDED".equals(row.linkedOrderState());
        if (now.isBefore(row.reservation().terms().expiresAt()) && !orderClosedEarly) {
            return new Pending();
        }
        Instant releaseAfter = row.releaseAfter();
        if (releaseAfter == null) {
            // First observation after expiry: retire and start the grace window.
            retireCoupon(key);
            releaseAfter = graceDeadline(key);
            store.startGrace(key, releaseAfter);
            return new Pending();
        }
        if (now.isBefore(releaseAfter)) {
            return new Pending();
        }
        // Grace elapsed: only release when the coupon shows no use. A used coupon without a
        // settled order is REVIEW, never an automatic release or debit.
        long storeId = NuvemshopCashbackOrders.legacyId(key.shop().externalId());
        String code = row.reservation().coupon() != null ? row.reservation().coupon() : coupons.codeFor(key);
        boolean orderClosed = "CANCELLED".equals(row.linkedOrderState())
                || "VOIDED".equals(row.linkedOrderState());
        try {
            var found = coupons.lookup(storeId, code);
            if (found.isPresent() && found.get().used() > 0 && !orderClosed) {
                store.markReview(key, "COUPON_USED_NO_ORDER");
                LOG.warn("cashback.checkout.review store={} generation={} reservation={} reason=COUPON_USED_NO_ORDER",
                        storeId, key.generation(), key.request());
                return new Pending();
            }
            if (found.isPresent() && found.get().valid()) {
                retireCoupon(key);
                return new Pending();
            }
        } catch (CashbackCouponReservations.CouponUnavailable unavailable) {
            return new Pending();
        }
        return new Closed(key, row.reservation().coupon());
    }
}
