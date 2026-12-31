package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackCouponReservations.validReference;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.CouponUnavailable;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Reservation;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Settlement is opt-in and best-effort (spike 2a): the platform order does not carry the checkout
 * cart/session, so paid evidence is coupon (code or provider id) + buyer (customer id or email
 * hash) + exact discount + paid_at. Any divergence goes to REVIEW, never to an automatic debit.
 * Releasing a hold requires the grace window plus reconciliation (see {@link Closed}); retiring
 * the coupon on the platform alone never releases balance.
 */
final class CashbackRedemptionSettlement {
    private final boolean enabled;
    private final Clock clock;
    private final Map<Kind, Platform> platforms;

    CashbackRedemptionSettlement(boolean enabled, Clock clock, Map<Kind, Platform> platforms) {
        this.enabled = enabled;
        this.clock = clock;
        this.platforms = Map.copyOf(platforms);
    }

    Outcome reconcile(Key key) {
        if (!enabled) {
            return Outcome.DISABLED;
        }
        var platform = platforms.get(key.shop().platform());
        if (platform == null || !platform.supports(key.shop())) {
            return Outcome.UNAVAILABLE;
        }
        try {
            return switch (platform.observe(key)) {
                case Paid payment when !key.equals(payment.key()) -> Outcome.REVIEW;
                case Paid payment -> platform.store().consume(payment, clock.instant());
                case Closed proof when !key.equals(proof.key()) -> Outcome.REVIEW;
                case Closed proof -> platform.store().release(proof);
                case Pending ignored -> Outcome.PENDING;
            };
        } catch (CouponUnavailable unavailable) {
            return Outcome.PENDING;
        }
    }

    /** Order-driven settlement (webhook order/paid): evidence was read from the platform order. */
    Outcome reconcilePaid(Paid payment) {
        if (!enabled) {
            return Outcome.DISABLED;
        }
        var platform = platforms.get(payment.key().shop().platform());
        if (platform == null || !platform.supports(payment.key().shop())) {
            return Outcome.UNAVAILABLE;
        }
        return platform.store().consume(payment, clock.instant());
    }

    /** Definitive closure after the grace window and reconciliation; never on retirement alone. */
    Outcome reconcileClosed(Closed proof) {
        if (!enabled) {
            return Outcome.DISABLED;
        }
        var platform = platforms.get(proof.key().shop().platform());
        if (platform == null || !platform.supports(proof.key().shop())) {
            return Outcome.UNAVAILABLE;
        }
        return platform.store().release(proof);
    }

    // The internal caller selects the original generation, including after uninstall or reinstall.
    Sweep reconcileExpired(Shop shop, long generation, UUID after, int limit) {
        if (generation < 1 || limit < 1 || limit > 50) {
            throw new IllegalArgumentException("Limite ou geração de conciliação inválida");
        }
        if (!enabled) {
            return new Sweep(List.of(), null);
        }
        var platform = platforms.get(shop.platform());
        if (platform == null || !platform.supports(shop)) {
            return new Sweep(List.of(), null);
        }
        var page = platform.store().expired(shop, generation, clock.instant(), after, limit).stream()
                .filter(key -> shop.equals(key.shop()) && generation == key.generation())
                .limit(limit).toList();
        return new Sweep(page.stream().map(this::reconcile).toList(),
                page.size() == limit ? page.getLast().request() : null);
    }

    record Sweep(List<Outcome> outcomes, UUID next) {}

    enum Outcome { DISABLED, UNAVAILABLE, PENDING, CONSUMED, RELEASED, ALREADY_SETTLED, REVIEW }

    sealed interface Evidence permits Paid, Closed, Pending {}

    // Relaxed paid evidence (spike 2a): the order proves coupon + buyer + amount + paid_at.
    // Cart/session are not available on the order and are deliberately not required; buyer is
    // proven by customer id and/or the hash of the order contact email matching the reservation.
    record Paid(Key key, String order, String buyer, String buyerEmailHash, String coupon,
            String couponProviderId, Currency currency, BigDecimal discount, BigDecimal captured,
            Instant paidAt, Instant orderCreatedAt) implements Evidence {
        Paid {
            Objects.requireNonNull(key);
            Objects.requireNonNull(paidAt);
            if (!validReference(order) || (buyer != null && !validReference(buyer))
                    || (buyerEmailHash != null && !buyerEmailHash.matches("[a-f0-9]{64}"))
                    || (buyer == null && buyerEmailHash == null)
                    || (coupon != null && !validReference(coupon))
                    || (couponProviderId != null && !validReference(couponProviderId))
                    || (coupon == null && couponProviderId == null)) {
                throw new IllegalArgumentException("Pagamento sem associação de Cashback");
            }
            discount = CashbackCalculation.money(discount, currency);
            captured = CashbackCalculation.money(captured, currency);
            if (discount.signum() == 0 || captured.signum() == 0) {
                throw new IllegalArgumentException("Valores de pagamento inválidos");
            }
        }

        boolean matches(Reservation reservation, String storedCouponProviderId, String storedBuyerEmailHash,
                Instant now) {
            var terms = reservation.terms();
            boolean couponMatches = (coupon != null && coupon.equals(reservation.coupon()))
                    || (couponProviderId != null && couponProviderId.equals(storedCouponProviderId));
            boolean buyerMatches = (buyer != null && buyer.equals(terms.buyer()))
                    || (buyerEmailHash != null && buyerEmailHash.equals(storedBuyerEmailHash));
            // Late payment (boleto/Pix) is accepted only when the order was created while the
            // coupon was still valid; the caller bounds how late via its late-payment window.
            boolean timely = paidAt.isBefore(terms.expiresAt())
                    || (orderCreatedAt != null && orderCreatedAt.isBefore(terms.expiresAt()));
            return key.equals(reservation.key()) && couponMatches && buyerMatches
                    && currency.equals(terms.currency())
                    && discount.compareTo(terms.discount()) == 0 && timely && !paidAt.isAfter(now);
        }
    }

    // Closure after expiry/abandonment/cancellation: coupon retired, grace window elapsed and
    // reconciliation found no paid use. This is the only path that releases the hold.
    record Closed(Key key, String coupon) implements Evidence {
        Closed {
            Objects.requireNonNull(key);
            if (coupon != null && !validReference(coupon)) {
                throw new IllegalArgumentException("Cupom inválido");
            }
        }
    }

    record Pending() implements Evidence {}

    interface Platform {
        boolean supports(Shop shop);
        // If the adapter cannot prove what happened in this generation, it must report uncertainty.
        Evidence observe(Key key) throws CouponUnavailable;
        Store store();
    }

    interface Store {
        Outcome consume(Paid payment, Instant now);
        Outcome release(Closed proof);
        List<Key> expired(Shop shop, long generation, Instant now, UUID after, int limit);
    }
}
