package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Credit;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Current;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Intent;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Quote;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Reservation;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.ReservationPreparation;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Retirement;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Store;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Terms;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Closed;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Outcome;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Paid;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class NuvemshopCashbackReservationStore implements Store, CashbackRedemptionSettlement.Store {
    private final JdbcTemplate db;
    private final CashbackRules rules;
    private final String app;
    private final Clock clock;
    private final CashbackEntitlements entitlements;
    private final TransactionTemplate transactions;
    private final Duration reservationTtl;
    private final BigDecimal maxPerRedemption;
    private final BigDecimal maxPerDay;

    NuvemshopCashbackReservationStore(JdbcTemplate db, CashbackRules rules, String app, Clock clock,
            PlatformTransactionManager manager, CashbackEntitlements entitlements) {
        this(db, rules, app, clock, manager, entitlements, Duration.ofMinutes(30), null, null);
    }

    NuvemshopCashbackReservationStore(JdbcTemplate db, CashbackRules rules, String app, Clock clock,
            PlatformTransactionManager manager, CashbackEntitlements entitlements, Duration reservationTtl,
            BigDecimal maxPerRedemption, BigDecimal maxPerDay) {
        this.db = db;
        this.rules = rules;
        this.app = app;
        this.clock = clock;
        this.entitlements = entitlements;
        this.reservationTtl = reservationTtl;
        this.maxPerRedemption = maxPerRedemption;
        this.maxPerDay = maxPerDay;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setTimeout(3);
    }

    @Override
    public boolean canRedeem(Intent intent) {
        return inScope(intent.key(), () -> Optional.of(eligibleBuyer(intent, installation(intent.key())).isPresent()))
                .orElse(false);
    }

    @Override
    public Optional<Quote> quote(Intent intent) {
        return inScope(intent.key(), () -> {
            var installation = installation(intent.key());
            return eligibleBuyer(intent, installation).filter(buyer -> !widgetPaused(intent.key()))
                    .flatMap(buyer -> effectiveRule(intent, installation).map(rule -> {
                    var credits = availableCredits(intent, installation, buyer);
                    var quotedAt = now();
                    var balance = credits.stream()
                            .filter(credit -> credit.expiresAt().isAfter(quotedAt))
                            .map(credit -> credit.available().max(BigDecimal.ZERO))
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    var amount = CashbackCalculation.redemptionCeiling(rule, intent.currency(), intent.eligibleBase(), balance);
                    return new Quote(intent.currency(), CashbackCalculation.money(balance, intent.currency()), amount);
                }));
        });
    }

    @Override
    public String widgetColor(Key key) {
        return inScope(key, () -> Optional.of(CashbackCustomization.colorFor(db, installation(key)))).orElse(null);
    }

    @Override
    public Optional<Reservation> prepare(Intent intent) {
        return inScope(intent.key(), () -> prepare(intent, installation(intent.key()), false));
    }

    @Override
    public Optional<ReservationPreparation> admitReplacement(Intent intent, Key previous) {
        var key = intent.key();
        if (!key.shop().equals(previous.shop()) || key.generation() != previous.generation() || key.equals(previous)) {
            return Optional.empty();
        }
        return inScope(key, () -> {
            var scope = installation(key);
            var buyer = eligibleBuyer(intent, scope);
            if (buyer.isEmpty()) {
                return Optional.empty();
            }
            // The installation lock orders both new admissions and changes to the pause setting.
            var admitted = db.query("""
                    SELECT previous_reservation_id = ? AND customer_id = ? AND checkout_cart = ?
                        AND checkout_session = ? AND currency = ? AND discount_amount = ?
                    FROM cashback_replacement_admissions
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    """, (row, index) -> row.getBoolean(1), previous.request().toString(), buyer.get(),
                    bytes(intent.cart()), bytes(intent.session()), intent.currency().getCurrencyCode(), intent.requested(),
                    app, scope.storeId(), scope.generation(), key.request().toString()).stream().findFirst();
            if (admitted.isPresent() ? !admitted.get() : widgetPaused(key)) {
                return Optional.empty();
            }
            if (admitted.isEmpty()) {
                requireOne(db.update("""
                        INSERT INTO cashback_replacement_admissions
                            (client_id, store_id, generation, reservation_id, previous_reservation_id,
                                customer_id, checkout_cart, checkout_session, currency, discount_amount)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, app, scope.storeId(), scope.generation(), key.request().toString(),
                        previous.request().toString(), buyer.get(), bytes(intent.cart()), bytes(intent.session()),
                        intent.currency().getCurrencyCode(), intent.requested()));
            }
            return Optional.of(() -> inScope(key, () -> prepare(intent, scope, true)));
        });
    }

    private Optional<Reservation> prepare(Intent intent, Installation installation, boolean replacementAdmitted) {
        var eligible = eligibleBuyer(intent, installation);
        if (eligible.isEmpty()) {
            return Optional.empty();
        }
        long buyer = eligible.get();
        var existing = read(intent.key(), installation, false);
        if (existing.isPresent()) {
            return existing.map(Current::reservation).filter(intent::matches);
        }

        if ((!replacementAdmitted && widgetPaused(intent.key())) || cartHeld(installation, intent.cart())) {
            return Optional.empty();
        }
        if (maxPerRedemption != null && intent.requested().compareTo(maxPerRedemption) > 0) {
            return Optional.empty();
        }
        if (maxPerDay != null && redeemedToday(installation, buyer).add(intent.requested())
                .compareTo(maxPerDay) > 0) {
            return Optional.empty();
        }
        var policy = effectiveRule(intent, installation);
        if (policy.isEmpty()) {
            return Optional.empty();
        }
        var available = availableCredits(intent, installation, buyer);
        return CashbackCouponReservations.plan(intent, policy.get(), now(), available, reservationTtl).map(plan -> {
            var terms = plan.terms();
            String reservation = intent.key().request().toString();
            db.update("""
                    INSERT INTO cashback_redemptions
                    (client_id, store_id, generation, reservation_id, customer_id, currency, state,
                        checkout_cart, checkout_session, discount_amount, minimum_products, coupon_expires_at,
                        created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'RESERVED', ?, ?, ?, ?, ?, ?)
                    """, app, installation.storeId(), installation.generation(), reservation, buyer,
                    terms.currency().getCurrencyCode(), bytes(terms.cart()), bytes(terms.session()), terms.discount(),
                    terms.minimumBase(), utc(terms.expiresAt()), utc(now()));
            for (var allocation : plan.allocations()) {
                db.update("""
                        INSERT INTO cashback_redemption_allocations
                        (client_id, store_id, generation, reservation_id, credit_order_id, amount)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """, app, installation.storeId(), installation.generation(), reservation,
                        allocation.order(), allocation.amount());
            }
            return new Reservation(intent.key(), terms, null, false);
        });
    }

    private Optional<CashbackRules.Settings> effectiveRule(Intent intent, Installation installation) {
        return rules.effectiveAt(installation, now()).map(CashbackRules.Version::settings)
                .filter(settings -> settings.currency().equals(intent.currency()));
    }

    private List<Credit> availableCredits(Intent intent, Installation installation, long buyer) {
        return db.query("""
                SELECT c.order_id, c.expires_at, c.remaining_amount - COALESCE((
                    SELECT SUM(a.amount)
                    FROM cashback_redemption_allocations a
                    JOIN cashback_redemptions r ON r.client_id = a.client_id AND r.store_id = a.store_id
                        AND r.generation = a.generation AND r.reservation_id = a.reservation_id
                    WHERE a.client_id = c.client_id AND a.store_id = c.store_id AND a.generation = c.generation
                        AND a.credit_order_id = c.order_id AND r.coupon_closed_at IS NULL
                        AND (r.state = 'RESERVED' OR (r.state = 'INVALIDATED' AND r.checkout_cart IS NOT NULL))
                ), 0) AS available
                FROM cashback_credits c
                WHERE c.client_id = ? AND c.store_id = ? AND c.generation = ? AND c.customer_id = ?
                    AND c.currency = ? AND c.state = 'AVAILABLE' AND c.expires_at > ? AND c.remaining_amount > 0
                ORDER BY c.expires_at, c.order_id
                FOR UPDATE
                """, (row, index) -> new Credit(row.getLong("order_id"), row.getBigDecimal("available"),
                        readInstant(row, "expires_at")), app, installation.storeId(), installation.generation(),
                buyer, intent.currency().getCurrencyCode(), utc(now()));
    }

    private Optional<Long> eligibleBuyer(Intent intent, Installation installation) {
        // Novo resgate exige entitlement ativo da loja. Baixa e liberação de
        // reserva já existente (consume/release) não passam por aqui.
        if (!lockInstallation(installation)
                || !entitlements.allows(app, installation.storeId(), now())) {
            return Optional.empty();
        }
        long buyer = NuvemshopCashbackOrders.legacyId(intent.buyer());
        return blockedByDebt(installation, buyer) ? Optional.empty() : Optional.of(buyer);
    }

    // Refund processing takes the same installation lock before it can add debt.
    private boolean blockedByDebt(Installation installation, long buyer) {
        return CashbackRefundPolicy.blocksRedemption(db, app, installation.storeId(), buyer);
    }

    @Override
    public boolean widgetPaused(Key key) {
        if (key.shop().platform() != Kind.NUVEMSHOP || !app.equals(key.shop().appId())) {
            return true;
        }
        var scope = installation(key);
        return db.query("""
                SELECT 1 FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND generation = ? AND revoked_at IS NULL
                    AND widget_paused_generation = generation
                """, (row, index) -> true, app, scope.storeId(), scope.generation()).stream().anyMatch(Boolean.TRUE::equals);
    }

    private boolean cartHeld(Installation installation, String cart) {
        return !db.query("""
                SELECT reservation_id FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND generation = ? AND checkout_cart = ?
                    AND coupon_closed_at IS NULL AND state IN ('RESERVED', 'INVALIDATED')
                LIMIT 1 FOR UPDATE
                """, (row, index) -> row.getString(1), app, installation.storeId(), installation.generation(),
                bytes(cart)).isEmpty();
    }

    @Override
    public Optional<Current> get(Key key) {
        return inScope(key, () -> {
            var installation = installation(key);
            return read(key, installation, lockInstallation(installation));
        });
    }

    @Override
    public boolean attach(Key key, String coupon) {
        return inScope(key, () -> {
            var installation = installation(key);
            var current = read(key, installation, lockInstallation(installation)).filter(Current::usable);
            if (current.isEmpty()) {
                return Optional.of(false);
            }
            String existing = current.get().reservation().coupon();
            if (existing != null) {
                return Optional.of(existing.equals(coupon));
            }
            int changed = db.update("""
                    UPDATE cashback_redemptions SET coupon_reference = ?
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    """, bytes(coupon), app, installation.storeId(), installation.generation(), key.request().toString());
            return Optional.of(changed == 1);
        }).orElse(false);
    }

    @Override
    public Retirement retireForReplacement(Intent intent, Key previous, BooleanSupplier retireCoupon) {
        var key = intent.key();
        if (!key.shop().equals(previous.shop()) || key.generation() != previous.generation()) {
            return Retirement.BLOCKED;
        }
        return inScope(key, () -> {
            var installation = installation(key);
            if (eligibleBuyer(intent, installation).isEmpty()) {
                return Optional.of(Retirement.BLOCKED);
            }
            if (!retireCoupon.getAsBoolean()) {
                return Optional.of(Retirement.PENDING);
            }
            closeLocked(previous, installation);
            return Optional.of(Retirement.RETIRED);
        }).orElse(Retirement.BLOCKED);
    }

    @Override
    public void close(Key key) {
        inScope(key, () -> {
            var installation = installation(key);
            lockInstallation(installation);
            closeLocked(key, installation);
            return Optional.empty();
        });
    }

    private int closeLocked(Key key, Installation installation) {
        return db.update("""
                UPDATE cashback_redemptions
                SET coupon_closed_at = ?, state = IF(state = 'RESERVED', 'RELEASED', state)
                WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    AND checkout_cart IS NOT NULL AND coupon_closed_at IS NULL
                    AND state IN ('RESERVED', 'INVALIDATED')
                """, utc(now()), app, installation.storeId(), installation.generation(), key.request().toString());
    }

    @Override
    public Outcome consume(Paid payment, Instant observedAt) {
        Key key = payment.key();
        return inScope(key, () -> Optional.of(consumeLocked(payment, observedAt, installation(key))))
                .orElse(Outcome.UNAVAILABLE);
    }

    private Outcome consumeLocked(Paid payment, Instant observedAt, Installation installation) {
        if (!lockInstallation(installation)) {
            return Outcome.REVIEW;
        }
        var stored = readStored(payment.key(), installation);
        if (stored.isEmpty() || !payment.matches(stored.get().reservation(),
                stored.get().couponProviderId(), stored.get().buyerEmailHash(), observedAt)) {
            return Outcome.REVIEW;
        }
        var row = stored.get();
        long order = NuvemshopCashbackOrders.legacyId(payment.order());
        if ("CONSUMED".equals(row.state())) {
            return Objects.equals(row.order(), order) && row.captured() != null
                    && row.captured().compareTo(payment.captured()) == 0
                    ? Outcome.ALREADY_SETTLED : Outcome.REVIEW;
        }
        if (!"RESERVED".equals(row.state()) || row.reservation().closed()
                || (row.order() != null && row.order() != order) || linkedToAnotherReservation(installation, order, payment.key())) {
            return Outcome.REVIEW;
        }

        // The debit always falls on the reservation buyer, even when the order proves identity
        // only by contact email (guest checkout with the same email).
        long buyer = row.buyer();
        String currency = payment.currency().getCurrencyCode();
        var allocations = db.query("""
                SELECT a.credit_order_id, a.amount, c.remaining_amount
                FROM cashback_redemption_allocations a
                JOIN cashback_credits c ON c.client_id = a.client_id AND c.store_id = a.store_id
                    AND c.generation = a.generation AND c.order_id = a.credit_order_id
                WHERE a.client_id = ? AND a.store_id = ? AND a.generation = ? AND a.reservation_id = ?
                    AND c.customer_id = ? AND c.currency = ? AND c.state = 'AVAILABLE'
                ORDER BY c.expires_at, c.order_id FOR UPDATE
                """, (result, index) -> new Debit(result.getLong("credit_order_id"), result.getBigDecimal("amount"),
                        result.getBigDecimal("remaining_amount")), app, installation.storeId(), installation.generation(),
                payment.key().request().toString(), buyer, currency);
        var total = allocations.stream().map(Debit::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(payment.discount()) != 0
                || allocations.stream().anyMatch(debit -> debit.remaining().compareTo(debit.amount()) < 0)) {
            return Outcome.REVIEW;
        }

        for (var debit : allocations) {
            requireOne(db.update("""
                    UPDATE cashback_credits SET remaining_amount = remaining_amount - ?
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ? AND remaining_amount >= ?
                    """, debit.amount(), app, installation.storeId(), installation.generation(), debit.order(), debit.amount()));
            String reference = "redemption:" + payment.key().request() + ":" + debit.order();
            CashbackLedger.writeMovement(db, app, installation.storeId(), debit.order(), "ADJUSTMENT", reference,
                    currency, debit.amount().negate(), utc(now()));
        }
        requireOne(db.update("""
                UPDATE cashback_redemptions
                SET state = 'CONSUMED', order_id = ?, captured_amount = ?, coupon_closed_at = ?,
                    review_reason = NULL, review_since = NULL
                WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    AND state = 'RESERVED' AND coupon_closed_at IS NULL
                """, order, payment.captured(), utc(now()),
                app, installation.storeId(), installation.generation(), payment.key().request().toString()));
        return Outcome.CONSUMED;
    }

    private boolean linkedToAnotherReservation(Installation installation, long order, Key key) {
        return !db.query("""
                SELECT reservation_id FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND generation = ? AND order_id = ? AND reservation_id <> ?
                FOR UPDATE
                """, (row, index) -> row.getString(1), app, installation.storeId(), installation.generation(),
                order, key.request().toString()).isEmpty();
    }

    @Override
    public Outcome release(Closed proof) {
        Key key = proof.key();
        return inScope(key, () -> {
            var installation = installation(key);
            // Terminal evidence can close a historical reservation under its own row lock.
            var stored = readStored(key, installation);
            if (stored.isEmpty() || !Objects.equals(proof.coupon(), stored.get().reservation().coupon())
                    || "CONSUMED".equals(stored.get().state())) {
                return Optional.of(Outcome.REVIEW);
            }
            if (stored.get().reservation().closed()) {
                return Optional.of(Outcome.ALREADY_SETTLED);
            }
            requireOne(closeLocked(key, installation));
            return Optional.of(Outcome.RELEASED);
        }).orElse(Outcome.UNAVAILABLE);
    }

    @Override
    public List<Key> expired(Shop shop, long generation, Instant at, UUID after, int limit) {
        if (shop.platform() != Kind.NUVEMSHOP || !app.equals(shop.appId())) {
            return List.of();
        }
        return db.query("""
                SELECT r.reservation_id FROM cashback_redemptions r
                WHERE r.client_id = ? AND r.store_id = ? AND r.generation = ?
                    AND r.checkout_cart IS NOT NULL AND r.coupon_closed_at IS NULL
                    AND r.state IN ('RESERVED', 'INVALIDATED') AND r.coupon_expires_at <= ?
                    AND r.reservation_id > ?
                ORDER BY r.reservation_id LIMIT ?
                """, (row, index) -> new Key(shop, generation, UUID.fromString(row.getString(1))),
                app, NuvemshopCashbackOrders.legacyId(shop.externalId()), generation, utc(at),
                after == null ? "" : after.toString(), limit);
    }


    // ---- Etapa 2b: checkout wiring, grace window, review and reconciliation sweeps ----

    BigDecimal redeemedToday(Installation installation, long buyer) {
        var dayStart = now().atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        var total = db.queryForObject("""
                SELECT COALESCE(SUM(discount_amount), 0) FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND generation = ? AND customer_id = ?
                    AND checkout_cart IS NOT NULL AND created_at >= ?
                    AND state IN ('RESERVED', 'INVALIDATED', 'CONSUMED')
                """, BigDecimal.class, app, installation.storeId(), installation.generation(), buyer, utc(dayStart));
        return total == null ? BigDecimal.ZERO : total;
    }

    /** Records provider coupon id and buyer email hash (never the code or the email in logs). */
    void recordCoupon(Key key, String couponProviderId, String buyerEmailHashHex) {
        inScope(key, () -> {
            var installation = installation(key);
            db.update("""
                    UPDATE cashback_redemptions
                    SET coupon_provider_id = COALESCE(coupon_provider_id, ?),
                        buyer_email_hash = COALESCE(buyer_email_hash, ?)
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    """, couponProviderId,
                    buyerEmailHashHex == null ? null : java.util.HexFormat.of().parseHex(buyerEmailHashHex),
                    app, installation.storeId(), installation.generation(), key.request().toString());
            return Optional.empty();
        });
    }

    Optional<Stored> stored(Key key) {
        return inScope(key, () -> readStored(key, installation(key)));
    }

    /** Starts (or keeps) the grace window: the hold is released only after this instant. */
    void startGrace(Key key, Instant releaseAfter) {
        inScope(key, () -> {
            var installation = installation(key);
            db.update("""
                    UPDATE cashback_redemptions
                    SET release_after = COALESCE(release_after, ?)
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                        AND coupon_closed_at IS NULL
                    """, utc(releaseAfter), app, installation.storeId(), installation.generation(),
                    key.request().toString());
            return Optional.empty();
        });
    }

    void markReview(Key key, String reason) {
        inScope(key, () -> {
            var installation = installation(key);
            db.update("""
                    UPDATE cashback_redemptions
                    SET review_reason = ?, review_since = COALESCE(review_since, ?)
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    """, reason, utc(now()), app, installation.storeId(), installation.generation(),
                    key.request().toString());
            return Optional.empty();
        });
    }

    /** Links a cancelled/voided order so reconciliation can release after the grace window. */
    void noteOrderClosed(Key key, long order, String orderState) {
        inScope(key, () -> {
            var installation = installation(key);
            db.update("""
                    UPDATE cashback_redemptions
                    SET order_id = COALESCE(order_id, ?), linked_order_state = ?
                    WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                        AND state IN ('RESERVED', 'INVALIDATED')
                    """, order, orderState, app, installation.storeId(), installation.generation(),
                    key.request().toString());
            return Optional.empty();
        });
    }

    /** Finds our reservation for a platform order, across generations of the same store. */
    Optional<Key> findByCoupon(long store, String couponCode, String couponProviderId) {
        if (couponCode == null && couponProviderId == null) {
            return Optional.empty();
        }
        var conditions = new java.util.ArrayList<String>();
        var args = new java.util.ArrayList<Object>();
        args.add(app);
        args.add(store);
        if (couponProviderId != null) {
            conditions.add("coupon_provider_id = ?");
            args.add(couponProviderId);
        }
        if (couponCode != null) {
            conditions.add("coupon_reference = ?");
            args.add(bytes(couponCode));
        }
        return db.query("""
                SELECT generation, reservation_id FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND checkout_cart IS NOT NULL AND (%s)
                ORDER BY generation DESC LIMIT 2
                """.formatted(String.join(" OR ", conditions)),
                (row, index) -> new Key(new Shop(Kind.NUVEMSHOP, app, Long.toString(store)),
                        row.getLong("generation"), UUID.fromString(row.getString("reservation_id"))),
                args.toArray()).stream().findFirst();
    }

    boolean hasAnyReservation(long store) {
        return !db.query("""
                SELECT 1 FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND checkout_cart IS NOT NULL
                LIMIT 1
                """, (row, index) -> true, app, store).isEmpty();
    }

    boolean hasOpenReservation(long store) {
        return !db.query("""
                SELECT 1 FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND checkout_cart IS NOT NULL
                    AND coupon_closed_at IS NULL AND state IN ('RESERVED', 'INVALIDATED')
                LIMIT 1
                """, (row, index) -> true, app, store).isEmpty();
    }

    /** Expired open reservations in every generation, oldest first (job sweep). */
    List<Key> expiredAllGenerations(Instant at, int limit) {
        return db.query("""
                SELECT store_id, generation, reservation_id FROM cashback_redemptions
                WHERE client_id = ? AND checkout_cart IS NOT NULL AND coupon_closed_at IS NULL
                    AND state IN ('RESERVED', 'INVALIDATED') AND coupon_expires_at <= ?
                ORDER BY coupon_expires_at LIMIT ?
                """, (row, index) -> new Key(new Shop(Kind.NUVEMSHOP, app, Long.toString(row.getLong("store_id"))),
                        row.getLong("generation"), UUID.fromString(row.getString("reservation_id"))),
                app, utc(at), limit);
    }

    /** Reservations whose coupon issuance outcome is still unknown and not yet expired. */
    List<Key> stuckIssuance(Instant createdBefore, Instant at, int limit) {
        return db.query("""
                SELECT store_id, generation, reservation_id FROM cashback_redemptions
                WHERE client_id = ? AND checkout_cart IS NOT NULL AND coupon_closed_at IS NULL
                    AND state = 'RESERVED' AND coupon_reference IS NULL
                    AND created_at IS NOT NULL AND created_at <= ? AND coupon_expires_at > ?
                ORDER BY created_at LIMIT ?
                """, (row, index) -> new Key(new Shop(Kind.NUVEMSHOP, app, Long.toString(row.getLong("store_id"))),
                        row.getLong("generation"), UUID.fromString(row.getString("reservation_id"))),
                app, utc(createdBefore), utc(at), limit);
    }

    long agedReviewCount(Instant olderThan) {
        var count = db.queryForObject("""
                SELECT COUNT(*) FROM cashback_redemptions
                WHERE client_id = ? AND review_since IS NOT NULL AND review_since <= ?
                    AND coupon_closed_at IS NULL
                """, Long.class, app, utc(olderThan));
        return count == null ? 0 : count;
    }

    void audit(long store, long generation, UUID reservation, UUID quote, String event,
            BigDecimal amount, String currency, Long order) {
        // Audit trail without coupon code or buyer email, by design.
        db.update("""
                INSERT INTO cashback_checkout_events
                    (client_id, store_id, generation, reservation_id, quote_id, event, amount, currency,
                        order_id, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, app, store, generation, reservation == null ? null : reservation.toString(),
                quote == null ? null : quote.toString(), event, amount, currency, order, utc(now()));
    }

    private static void requireOne(int count) {
        if (count != 1) {
            throw new IllegalStateException("Baixa de Cashback incompleta");
        }
    }

    private Optional<Current> read(Key key, Installation installation, boolean active) {
        return readStored(key, installation).map(row -> new Current(row.reservation(),
                active && "RESERVED".equals(row.state()) && !row.reservation().closed()
                        && !blockedByDebt(installation, row.buyer())
                         && row.reservation().terms().expiresAt().isAfter(now())));
    }

    private Optional<Stored> readStored(Key key, Installation installation) {
        return db.query("""
                SELECT customer_id, checkout_cart, checkout_session, currency, discount_amount,
                    minimum_products, coupon_expires_at, coupon_reference, coupon_closed_at, state,
                    order_id, captured_amount, merchandise_only, coupon_provider_id, buyer_email_hash,
                    review_reason, release_after, linked_order_state
                FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND generation = ? AND reservation_id = ?
                    AND checkout_cart IS NOT NULL
                FOR UPDATE
                """, (row, index) -> {
                    long buyer = row.getLong("customer_id");
                    var terms = new Terms(Long.toString(buyer), text(row, "checkout_cart"),
                            text(row, "checkout_session"), Currency.getInstance(row.getString("currency")),
                            row.getBigDecimal("discount_amount"), row.getBigDecimal("minimum_products"), 1,
                            readInstant(row, "coupon_expires_at"));
                    String state = row.getString("state");
                    boolean reserved = "RESERVED".equals(state);
                    boolean closed = row.getObject("coupon_closed_at") != null
                            || (!reserved && !"INVALIDATED".equals(state));
                    byte[] emailHash = row.getBytes("buyer_email_hash");
                    var releaseAfter = row.getObject("release_after", LocalDateTime.class);
                    return new Stored(new Reservation(key, terms, text(row, "coupon_reference"), closed), buyer, state,
                            row.getObject("order_id", Long.class), row.getBigDecimal("captured_amount"),
                            row.getBoolean("merchandise_only"), row.getString("coupon_provider_id"),
                            emailHash == null ? null : java.util.HexFormat.of().formatHex(emailHash),
                            row.getString("review_reason"),
                            releaseAfter == null ? null : releaseAfter.toInstant(ZoneOffset.UTC),
                            row.getString("linked_order_state"));
                }, app, installation.storeId(), installation.generation(), key.request().toString()).stream()
                .findFirst();
    }

    private boolean lockInstallation(Installation installation) {
        return db.query("""
                SELECT generation, revoked_at FROM cashback_installations
                WHERE client_id = ? AND store_id = ? FOR UPDATE
                """, (row, index) -> row.getLong("generation") == installation.generation()
                        && row.getObject("revoked_at") == null, app, installation.storeId())
                .stream().findFirst().orElse(false);
    }

    private <T> Optional<T> inScope(Key key, Supplier<Optional<T>> work) {
        if (key.shop().platform() != Kind.NUVEMSHOP || !app.equals(key.shop().appId())) {
            return Optional.empty();
        }
        return transactions.execute(status -> work.get());
    }

    private Installation installation(Key key) {
        return new Installation(app, NuvemshopCashbackOrders.legacyId(key.shop().externalId()), key.generation());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(ResultSet row, String column) throws SQLException {
        byte[] value = row.getBytes(column);
        return value == null ? null : new String(value, StandardCharsets.UTF_8);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant readInstant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    record Stored(Reservation reservation, long buyer, String state, Long order, BigDecimal captured,
            boolean merchandiseOnly, String couponProviderId, String buyerEmailHash, String reviewReason,
            Instant releaseAfter, String linkedOrderState) {}
    private record Debit(long order, BigDecimal amount, BigDecimal remaining) {}
}
