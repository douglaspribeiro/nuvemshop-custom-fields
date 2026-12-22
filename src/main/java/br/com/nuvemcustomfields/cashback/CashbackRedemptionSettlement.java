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

/** Settlement is opt-in and requires authoritative evidence from a provider for this installation. */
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

    // The adapter proves the captured payment actually used this coupon on this checkout.
    record Paid(Key key, String order, String buyer, String cart, String session, String coupon,
            Currency currency, BigDecimal eligibleBase, BigDecimal discount, BigDecimal captured, boolean merchandiseOnly,
            Instant paidAt) implements Evidence {
        Paid {
            Objects.requireNonNull(key);
            Objects.requireNonNull(paidAt);
            if (!validReference(order) || !validReference(buyer) || !validReference(cart)
                    || !validReference(session) || !validReference(coupon)) {
                throw new IllegalArgumentException("Pagamento sem associação de Cashback");
            }
            eligibleBase = CashbackCalculation.money(eligibleBase, currency);
            discount = CashbackCalculation.money(discount, currency);
            captured = CashbackCalculation.money(captured, currency);
            if (discount.signum() == 0 || captured.signum() == 0) {
                throw new IllegalArgumentException("Valores de pagamento inválidos");
            }
        }

        boolean matches(Reservation reservation, Instant now) {
            var terms = reservation.terms();
            return key.equals(reservation.key()) && coupon.equals(reservation.coupon()) && buyer.equals(terms.buyer())
                    && cart.equals(terms.cart()) && session.equals(terms.session()) && currency.equals(terms.currency())
                    && discount.compareTo(terms.discount()) == 0 && eligibleBase.compareTo(terms.minimumBase()) >= 0 && paidAt.isBefore(terms.expiresAt())
                    && !paidAt.isAfter(now);
        }
    }

    // Definitive proof of expiry or abandonment: issuance/use sealed and no pending or captured payment.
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
