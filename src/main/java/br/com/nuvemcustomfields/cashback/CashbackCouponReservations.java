package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class CashbackCouponReservations {
    private final boolean enabled;
    private final Clock clock;
    private final Map<Kind, Platform> platforms;

    CashbackCouponReservations(boolean enabled, Clock clock, Map<Kind, Platform> platforms) {
        this.enabled = enabled;
        this.clock = clock;
        this.platforms = Map.copyOf(platforms);
    }

    Optional<Quote> quote(Shop shop, String checkoutProof) {
        if (!enabled) {
            return Optional.empty();
        }
        var platform = platforms.get(shop.platform());
        if (platform == null || !platform.supports(shop)) {
            return Optional.empty();
        }
        return verifiedIntent(platform, shop, checkoutProof).flatMap(intent -> platform.store().quote(intent));
    }

    Result reserve(Shop shop, String checkoutProof) {
        if (!enabled) {
            return Result.of(Status.DISABLED);
        }
        var platform = platforms.get(shop.platform());
        if (platform == null || !platform.supports(shop)) {
            return Result.of(Status.UNAVAILABLE);
        }
        var intent = verifiedIntent(platform, shop, checkoutProof);
        if (intent.isEmpty()) {
            return Result.of(Status.DENIED);
        }
        return platform.store().prepare(intent.get())
                .map(reservation -> resolve(platform, reservation.key(), true))
                .orElseGet(() -> Result.of(Status.DENIED));
    }

    private static Optional<Intent> verifiedIntent(Platform platform, Shop shop, String checkoutProof) {
        // The adapter verifies the buyer, installation and amount against the current checkout.
        return platform.verify(shop, checkoutProof).filter(verified -> shop.equals(verified.key().shop()));
    }

    Optional<CartQuote> requote(Shop shop, String checkoutProof) {
        return cartPlatform(shop).flatMap(platform -> verifiedCart(platform, shop, checkoutProof)
                .flatMap(cart -> requote(platform, cart)));
    }

    private Optional<CartQuote> requote(CartPlatform platform, CartChange cart) {
        var applicable = cart.applicable();
        if (cart.previous() != null) {
            var previous = previousReservation(platform, cart);
            if (previous.isEmpty()) {
                return Optional.empty();
            }
            if (incompatible(cart, previous.get(), applicable)) {
                if (retirePrevious(platform, cart, previous.get()) == Retirement.BLOCKED) {
                    return Optional.empty();
                }
                // A new offer needs a fresh checkout after removal and must stay unavailable while pending.
                applicable = BigDecimal.ZERO.setScale(applicable.scale());
            } else if (!platform.store().canRedeem(cart.intent())) {
                return Optional.empty();
            }
        }
        if (platform.store().widgetPaused(cart.intent().key())) {
            return Optional.empty();
        }
        return Optional.of(new CartQuote(cart.revision(), cart.intent().currency(),
                cart.availableAfterReplacement(), applicable, platform.store().widgetColor(cart.intent().key())));
    }

    Result applyCart(Shop shop, String checkoutProof) {
        if (!enabled) {
            return Result.of(Status.DISABLED);
        }
        var capability = cartPlatform(shop);
        if (capability.isEmpty()) {
            return Result.of(Status.UNAVAILABLE);
        }
        var platform = capability.get();
        var verified = verifiedCart(platform, shop, checkoutProof);
        if (verified.isEmpty()) {
            return Result.of(Status.CHANGED);
        }
        var cart = verified.get();
        var intent = cart.intent();
        var applicable = cart.applicable();
        boolean approved = applicable.signum() > 0 && intent.requested().compareTo(applicable) == 0;
        ReservationPreparation preparation = () -> platform.store().prepare(intent);
        if (cart.previous() != null) {
            var previous = previousReservation(platform, cart);
            if (previous.isEmpty()) {
                return Result.of(Status.CHANGED);
            }
            var prior = previous.get();
            if (!prior.closed() && incompatible(cart, prior, applicable)) {
                var retirement = retirePrevious(platform, cart, prior);
                return Result.of(retirement == Retirement.PENDING ? Status.PENDING : Status.CHANGED);
            }
            if (approved) {
                var admitted = platform.store().admitReplacement(intent, prior.key());
                if (admitted.isEmpty()) {
                    return Result.of(Status.CHANGED);
                }
                var retirement = retirePrevious(platform, cart, prior);
                if (retirement != Retirement.RETIRED) {
                    return Result.of(retirement == Retirement.BLOCKED ? Status.CHANGED : Status.PENDING);
                }
                preparation = admitted.get();
            }
        }
        if (!approved) {
            return Result.of(Status.CHANGED);
        }

        try {
            var reserved = preparation.prepare();
            if (reserved.isEmpty()) {
                return Result.of(Status.CHANGED);
            }
            var result = resolve(platform, reserved.get().key(), true);
            if (result.status() != Status.ISSUED) {
                return result;
            }
            return switch (platform.applyCurrent(cart, result.coupon(), result.terms())) {
                case APPLIED -> new Result(Status.APPLIED, result.coupon(), result.terms());
                case CHANGED -> retire(platform, intent.key()).status() == Status.DENIED
                        ? Result.of(Status.CHANGED) : Result.of(Status.PENDING);
                case UNKNOWN -> Result.of(Status.PENDING);
            };
        } catch (CouponUnavailable unavailable) {
            return Result.of(Status.PENDING);
        }
    }

    private Optional<CartPlatform> cartPlatform(Shop shop) {
        return enabled && platforms.get(shop.platform()) instanceof CartPlatform platform && platform.supports(shop)
                ? Optional.of(platform) : Optional.empty();
    }

    private Optional<CartChange> verifiedCart(CartPlatform platform, Shop shop, String proof) {
        return platform.verifyCart(shop, proof)
                .filter(cart -> shop.equals(cart.intent().key().shop()))
                .filter(cart -> platform.store().canRedeem(cart.intent()));
    }

    private Optional<Reservation> previousReservation(CartPlatform platform, CartChange cart) {
        return platform.store().get(cart.previous()).map(Current::reservation)
                .filter(previous -> sameCart(cart.intent(), previous)
                        && Objects.equals(cart.expectedCoupon(), previous.coupon()));
    }

    private static boolean incompatible(CartChange cart, Reservation previous, BigDecimal applicable) {
        var terms = previous.terms();
        return terms.discount().compareTo(applicable) > 0
                || terms.minimumBase().compareTo(cart.intent().eligibleBase()) > 0;
    }

    private Retirement retirePrevious(CartPlatform platform, CartChange cart, Reservation previous) {
        if (previous.closed()) {
            return platform.store().canRedeem(cart.intent()) ? Retirement.RETIRED : Retirement.BLOCKED;
        }
        try {
            return platform.store().retireForReplacement(cart.intent(), previous.key(), () -> platform.retireForCart(cart));
        } catch (CouponUnavailable unavailable) {
            return Retirement.PENDING;
        }
    }

    private static boolean sameCart(Intent intent, Reservation reservation) {
        var terms = reservation.terms();
        return intent.buyer().equals(terms.buyer()) && intent.cart().equals(terms.cart())
                && intent.session().equals(terms.session()) && intent.currency().equals(terms.currency());
    }

    // Retries can also be driven from a stored key without retaining a buyer credential or proof.
    Result reconcile(Key key) {
        if (!enabled) {
            return Result.of(Status.DISABLED);
        }
        var platform = platforms.get(key.shop().platform());
        if (platform == null || !platform.supports(key.shop())) {
            return Result.of(Status.UNAVAILABLE);
        }
        return resolve(platform, key, false);
    }

    private Result resolve(Platform platform, Key key, boolean verified) {
        var current = platform.store().get(key);
        if (current.isEmpty() || current.get().reservation().closed()) {
            return Result.of(Status.DENIED);
        }
        var reservation = current.get().reservation();
        if (!current.get().usable() || !reservation.terms().expiresAt().isAfter(now())) {
            return retire(platform, key);
        }
        if (reservation.coupon() != null) {
            return new Result(Status.ISSUED, reservation.coupon(), reservation.terms());
        }

        try {
            var outcome = verified ? platform.issue(key, reservation.terms()) : platform.lookup(key);
            return switch (outcome) {
                case Issued(var coupon, var terms) -> {
                    if (!reservation.terms().equals(terms) || !validReference(coupon)) {
                        yield Result.of(Status.PENDING);
                    }
                    if (!platform.store().attach(key, coupon) || !reservation.terms().expiresAt().isAfter(now())) {
                        yield retire(platform, key);
                    }
                    yield new Result(Status.ISSUED, coupon, reservation.terms());
                }
                case NoCoupon ignored -> {
                    platform.store().close(key);
                    yield Result.of(Status.DENIED);
                }
                case Unknown ignored -> Result.of(Status.PENDING);
            };
        } catch (CouponUnavailable unavailable) {
            return Result.of(Status.PENDING);
        }
    }

    private Result retire(Platform platform, Key key) {
        try {
            if (platform.retire(key)) {
                platform.store().close(key);
                return Result.of(Status.DENIED);
            }
        } catch (CouponUnavailable unavailable) {
            return Result.of(Status.PENDING);
        }
        return Result.of(Status.PENDING);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    enum Status { DISABLED, UNAVAILABLE, DENIED, PENDING, ISSUED, CHANGED, APPLIED }

    record Result(Status status, String coupon, Terms terms) {
        static Result of(Status status) {
            return new Result(status, null, null);
        }
    }

    record Key(Shop shop, long generation, UUID request) {
        Key {
            Objects.requireNonNull(shop);
            Objects.requireNonNull(request);
            if (generation < 1) {
                throw new IllegalArgumentException("Geração da instalação inválida");
            }
        }
    }

    record Intent(Key key, String buyer, String cart, String session, Currency currency,
            BigDecimal eligibleBase, BigDecimal requested) {
        Intent {
            Objects.requireNonNull(key);
            if (!validReference(buyer) || !validReference(cart) || !validReference(session)) {
                throw new IllegalArgumentException("Contexto do checkout inválido");
            }
            eligibleBase = CashbackCalculation.money(eligibleBase, currency);
            requested = CashbackCalculation.money(requested, currency);
        }

        boolean matches(Reservation reservation) {
            return buyer.equals(reservation.terms().buyer()) && cart.equals(reservation.terms().cart())
                    && session.equals(reservation.terms().session()) && currency.equals(reservation.terms().currency())
                    && requested.equals(reservation.terms().discount())
                    && eligibleBase.compareTo(reservation.terms().minimumBase()) >= 0;
        }
    }

    record Terms(String buyer, String cart, String session, Currency currency, BigDecimal discount,
            BigDecimal minimumBase, int maximumUses, Instant expiresAt) {
        Terms {
            discount = CashbackCalculation.money(discount, currency);
            minimumBase = CashbackCalculation.money(minimumBase, currency);
        }
    }

    record Reservation(Key key, Terms terms, String coupon, boolean closed) {}

    record Current(Reservation reservation, boolean usable) {}

    record Quote(Currency currency, BigDecimal available, BigDecimal applicable) {}

    record Credit(long order, BigDecimal available, Instant expiresAt) {}
    record Allocation(long order, BigDecimal amount) {}
    record Plan(Terms terms, List<Allocation> allocations) {}

    // Credits arrive locked, in expiration order, with existing holds already deducted.
    static Optional<Plan> plan(Intent intent, CashbackRules.Settings rule, Instant now, List<Credit> credits) {
        return plan(intent, rule, now, credits, Duration.ofHours(24));
    }

    static Optional<Plan> plan(Intent intent, CashbackRules.Settings rule, Instant now, List<Credit> credits,
            Duration ttl) {
        if (intent.requested().signum() <= 0 || !rule.currency().equals(intent.currency())) {
            return Optional.empty();
        }
        var ceiling = CashbackCalculation.redemptionCeiling(
                rule, intent.currency(), intent.eligibleBase(), intent.requested());
        if (intent.requested().compareTo(ceiling) > 0) {
            return Optional.empty();
        }

        var remaining = intent.requested();
        var expiry = now.plus(ttl);
        var allocations = new ArrayList<Allocation>();
        for (var credit : credits) {
            if (credit.available().signum() <= 0 || !credit.expiresAt().isAfter(now)) {
                continue;
            }
            var amount = remaining.min(credit.available());
            allocations.add(new Allocation(credit.order(), amount));
            remaining = remaining.subtract(amount);
            if (credit.expiresAt().isBefore(expiry)) {
                expiry = credit.expiresAt();
            }
            if (remaining.signum() == 0) {
                var minimum = CashbackCalculation.minimumBaseForDiscount(rule, intent.requested()).orElseThrow();
                return Optional.of(new Plan(new Terms(intent.buyer(), intent.cart(), intent.session(), intent.currency(),
                        intent.requested(), minimum, 1, expiry), List.copyOf(allocations)));
            }
        }
        return Optional.empty();
    }

    static boolean validReference(String reference) {
        return reference != null && !reference.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(reference)
                && reference.getBytes(StandardCharsets.UTF_8).length <= 512;
    }

    enum Retirement { BLOCKED, PENDING, RETIRED }

    @FunctionalInterface
    interface ReservationPreparation {
        Optional<Reservation> prepare();
    }

    interface Store {
        boolean canRedeem(Intent intent);
        // Serialize the debt check, bounded provider retirement and release of the hold.
        Retirement retireForReplacement(Intent intent, Key previous, BooleanSupplier retireCoupon);
        Optional<Quote> quote(Intent intent);
        default boolean widgetPaused(Key key) { return false; }
        default String widgetColor(Key key) { return null; }
        Optional<Reservation> prepare(Intent intent);

        // Commit admission before retirement so the same replacement can resume after an uncertain response.
        Optional<ReservationPreparation> admitReplacement(Intent intent, Key previous);
        Optional<Current> get(Key key);
        boolean attach(Key key, String coupon);
        void close(Key key);
    }

    interface Platform {
        // Best-effort (spike 2a): the platform does NOT bind the coupon to buyer/session/cart and
        // application is not atomic against cart revisions. True only means the adapter can issue a
        // single-use absolute coupon with minimum base and short validity; the layers around it
        // (secret long code, email check on settlement, pilot caps, grace window, REVIEW on any
        // divergence) carry the risk the platform does not eliminate.
        boolean supports(Shop shop);
        Optional<Intent> verify(Shop shop, String checkoutProof);
        Store store();

        // Idempotent for the full key, including concurrent calls and unknown prior results.
        Issue issue(Key key, Terms terms) throws CouponUnavailable;

        // Reconciliation may discover an existing coupon. It never creates one.
        Issue lookup(Key key) throws CouponUnavailable;

        // True proves there is no payable order pending and no possible current or future use/issue.
        boolean retire(Key key) throws CouponUnavailable;
    }

    record CartQuote(String revision, Currency currency, BigDecimal available, BigDecimal applicable, String widgetColor) {}

    record CartChange(Intent intent, String revision, String expectedCoupon, Key previous,
            CashbackCalculation.Amounts amounts, CashbackRules.Settings rule, BigDecimal availableAfterReplacement,
            boolean compatibleDiscounts) {
        CartChange {
            if (!intent.currency().equals(amounts.currency()) || !intent.eligibleBase().equals(amounts.productBase())
                    || !validReference(revision) || (expectedCoupon != null && !validReference(expectedCoupon))
                    || (previous != null && (!intent.key().shop().equals(previous.shop())
                        || intent.key().generation() != previous.generation() || intent.key().equals(previous)
                        || expectedCoupon == null))) {
                throw new IllegalArgumentException("Troca de cupom inválida");
            }
            availableAfterReplacement = CashbackCalculation.money(availableAfterReplacement, intent.currency());
        }

        BigDecimal applicable() {
            var balance = compatibleDiscounts ? availableAfterReplacement : BigDecimal.ZERO;
            return CashbackCalculation.redemptionCeiling(rule, intent.currency(), amounts.productBase(), balance);
        }
    }

    enum CartApplication { APPLIED, CHANGED, UNKNOWN }

    interface CartPlatform extends Platform {
        // Verify a current cart snapshot authorized to remove its ineligible Cashback coupon.
        // Application proofs also bind the approved quote and current revision.
        // Include only eligible products net of discounts that remain, and only reclaimable balance from this cart.
        Optional<CartChange> verifyCart(Shop shop, String checkoutProof);

        // Compare the current checkout with the approved snapshot before removing the predecessor.
        // True also seals its issuance and proves no current, future or pending paid use. Idempotent by key.
        // Uses a bounded deadline within the store transaction and never calls back into the store.
        boolean retireForCart(CartChange cart) throws CouponUnavailable;

        // Compare and replace a single coupon atomically against the authorized revision and expected coupon.
        // Recheck eligibility, minimum, identity and expiry. Account for our own predecessor removal on retry.
        // APPLIED proves linkage at the quoted amount. A retry for the same key must not apply twice.
        CartApplication applyCurrent(CartChange cart, String coupon, Terms terms) throws CouponUnavailable;
    }

    sealed interface Issue permits Issued, NoCoupon, Unknown {}
    record Issued(String coupon, Terms terms) implements Issue {}
    // Definitive failure: issuance for this key has been sealed, with no coupon or pending use.
    // Definitive failure: issuance for this key has been sealed, with no coupon or pending use.
    // A best-effort adapter that cannot prove sealing must return Unknown instead.
    record NoCoupon() implements Issue {}
    record Unknown() implements Issue {}
    static final class CouponUnavailable extends RuntimeException {}
}
