package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Intent;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Status;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Checkout redemption API logic (etapa 2b). Identity is the checkout email matching the balance
 * email (spike 2a: no platform-signed buyer proof exists), bounded by pilot caps, single-use
 * quotes and rate limiting. Every non-positive outcome is the same uniform "unavailable" so the
 * API does not reveal whether an email has balance, is blocked by debt, or the store is outside
 * the pilot. Coupon codes and emails are never logged.
 */
final class CashbackCheckoutService {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackCheckoutService.class);

    private final JdbcTemplate db;
    private final CashbackOAuth oauth;
    private final CashbackCheckoutProperties properties;
    private final CashbackCouponReservations reservations;
    private final NuvemshopCashbackCheckoutPlatform platform;
    private final NuvemshopCashbackReservationStore store;
    private final Clock clock;

    CashbackCheckoutService(JdbcTemplate db, CashbackOAuth oauth, CashbackCheckoutProperties properties,
            CashbackCouponReservations reservations, NuvemshopCashbackCheckoutPlatform platform,
            NuvemshopCashbackReservationStore store, Clock clock) {
        this.db = db;
        this.oauth = oauth;
        this.properties = properties;
        this.reservations = reservations;
        this.platform = platform;
        this.store = store;
        this.clock = clock;
    }

    record QuoteResult(boolean available, UUID quoteId, String currency, BigDecimal availableAmount,
            BigDecimal applicable, BigDecimal remaining, Instant expiresAt, String widgetColor) {
        static QuoteResult unavailable(String currency) {
            var zero = BigDecimal.ZERO;
            return new QuoteResult(false, null, currency, zero, zero, zero, null, null);
        }
    }

    record ApplyResult(String status, UUID reservationId, String couponCode, BigDecimal discount,
            String currency, Instant expiresAt) {
        static ApplyResult of(String status) {
            return new ApplyResult(status, null, null, null, null, null);
        }
    }

    record ReservationResult(String status, UUID reservationId, Instant releaseAfter) {
        static ReservationResult of(String status) {
            return new ReservationResult(status, null, null);
        }
    }

    private record CurrentInstallation(Installation installation, String scopes, boolean widgetPaused) {}

    private record StoredQuote(long generation, long customerId, String emailHash, String cart, String session,
            String currency, BigDecimal eligibleBase, BigDecimal applicable, Instant expiresAt,
            Instant consumedAt, String consumedBy) {}

    private record StoredReservation(long generation, long customerId, String state, boolean closed,
            String emailHash, BigDecimal discount, String currency, Instant expiresAt, String coupon) {}

    QuoteResult quote(long storeId, String rawEmail, String customerId, String cart, String session,
            String currencyCode, BigDecimal eligibleBase) {
        String email = CashbackWallet.normalizedEmail(rawEmail);
        Currency currency = currency(currencyCode);
        if (email == null || currency == null || eligibleBase == null || eligibleBase.signum() <= 0
                || !properties.pilotStore(storeId)) {
            return QuoteResult.unavailable(currencyCode);
        }
        var current = currentInstallation(storeId);
        if (current.isEmpty() || !canRedeem(current.get())) {
            return QuoteResult.unavailable(currencyCode);
        }
        var installation = current.get().installation();
        var buyer = resolveBuyer(installation, email);
        if (buyer.isEmpty() || (customerId != null && !customerId.isBlank()
                && !customerId.strip().equals(Long.toString(buyer.get())))) {
            return QuoteResult.unavailable(currencyCode);
        }
        String emailHash = emailHash(email);
        var shop = shop(storeId);
        var key = new Key(shop, installation.generation(), UUID.randomUUID());
        Intent intent;
        try {
            intent = new Intent(key, Long.toString(buyer.get()), cart, session, currency, eligibleBase,
                    BigDecimal.ZERO);
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return QuoteResult.unavailable(currencyCode);
        }
        var quoted = reservations.quote(shop, platform.attest(intent, emailHash));
        if (quoted.isEmpty()) {
            return QuoteResult.unavailable(currencyCode);
        }
        var quote = quoted.get();
        BigDecimal dailyRemaining = properties.maxPerDay()
                .subtract(store.redeemedToday(installation, buyer.get()));
        BigDecimal applicable = quote.applicable().min(properties.maxPerRedemption()).min(dailyRemaining);
        applicable = floorMoney(applicable, currency);
        if (applicable.signum() <= 0) {
            return QuoteResult.unavailable(currencyCode);
        }
        UUID quoteId = UUID.randomUUID();
        Instant now = now();
        Instant expiresAt = now.plus(properties.quoteTtl());
        db.update("""
                INSERT INTO cashback_checkout_quotes
                    (client_id, store_id, generation, quote_id, customer_id, buyer_email_hash, checkout_cart,
                        checkout_session, currency, eligible_base, available_amount, applicable_amount,
                        expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, oauth.clientId(), storeId, installation.generation(), quoteId.toString(), buyer.get(),
                HexFormat.of().parseHex(emailHash), bytes(cart), bytes(session), currencyCode,
                CashbackCalculation.money(eligibleBase, currency), quote.available(), applicable,
                utc(expiresAt), utc(now));
        store.audit(storeId, installation.generation(), null, quoteId, "QUOTE", applicable, currencyCode, null);
        LOG.info("cashback.checkout.quote store={} generation={} applicable={} currency={}",
                storeId, installation.generation(), applicable, currencyCode);
        return new QuoteResult(true, quoteId, currencyCode, quote.available(), applicable,
                quote.available().subtract(applicable), expiresAt, store.widgetColor(key));
    }

    ApplyResult apply(long storeId, UUID quoteId, UUID requestId, String rawEmail, String cart, String session,
            String currencyCode, BigDecimal eligibleBase, boolean existingCouponPresent,
            boolean replaceConfirmed) {
        String email = CashbackWallet.normalizedEmail(rawEmail);
        if (email == null || quoteId == null || requestId == null || !properties.pilotStore(storeId)) {
            return ApplyResult.of("unavailable");
        }
        var current = currentInstallation(storeId);
        if (current.isEmpty() || !canRedeem(current.get())) {
            return ApplyResult.of("unavailable");
        }
        var installation = current.get().installation();
        var stored = readQuote(storeId, quoteId);
        if (stored.isEmpty()) {
            return ApplyResult.of("changed");
        }
        var quote = stored.get();
        String emailHash = emailHash(email);
        if (quote.generation() != installation.generation() || !emailHash.equals(quote.emailHash())
                || !quote.cart().equals(cart) || !quote.session().equals(session)
                || !quote.currency().equals(currencyCode) || eligibleBase == null
                || eligibleBase.compareTo(quote.eligibleBase()) < 0) {
            return ApplyResult.of("changed");
        }
        if (quote.consumedAt() != null) {
            return quote.consumedBy() != null && quote.consumedBy().equals(requestId.toString())
                    ? existingReservation(storeId, requestId) : ApplyResult.of("changed");
        }
        if (!quote.expiresAt().isAfter(now())) {
            return ApplyResult.of("changed");
        }
        if (existingCouponPresent && !replaceConfirmed) {
            return ApplyResult.of("replace_confirmation_required");
        }
        int consumed = db.update("""
                UPDATE cashback_checkout_quotes SET consumed_at = ?, consumed_by_request = ?
                WHERE client_id = ? AND store_id = ? AND generation = ? AND quote_id = ?
                    AND consumed_at IS NULL AND expires_at > ?
                """, utc(now()), requestId.toString(), oauth.clientId(), storeId, installation.generation(),
                quoteId.toString(), utc(now()));
        if (consumed != 1) {
            var reread = readQuote(storeId, quoteId);
            return reread.isPresent() && requestId.toString().equals(reread.get().consumedBy())
                    ? existingReservation(storeId, requestId) : ApplyResult.of("changed");
        }
        var shop = shop(storeId);
        var key = new Key(shop, installation.generation(), requestId);
        Intent intent;
        try {
            intent = new Intent(key, Long.toString(quote.customerId()), cart, session,
                    Currency.getInstance(currencyCode), eligibleBase, quote.applicable());
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return ApplyResult.of("changed");
        }
        var result = reservations.reserve(shop, platform.attest(intent, emailHash));
        if (result.status() == Status.ISSUED) {
            store.audit(storeId, installation.generation(), requestId, quoteId, "APPLY_ISSUED",
                    result.terms().discount(), currencyCode, null);
            LOG.info("cashback.checkout.apply_issued store={} generation={} reservation={} amount={}",
                    storeId, installation.generation(), requestId, result.terms().discount());
            return new ApplyResult("coupon_issued", requestId, result.coupon(), result.terms().discount(),
                    currencyCode, result.terms().expiresAt());
        }
        if (result.status() == Status.PENDING) {
            store.audit(storeId, installation.generation(), requestId, quoteId, "APPLY_PENDING",
                    quote.applicable(), currencyCode, null);
            return new ApplyResult("pending", requestId, null, quote.applicable(), currencyCode, null);
        }
        store.audit(storeId, installation.generation(), requestId, quoteId, "APPLY_DENIED",
                quote.applicable(), currencyCode, null);
        return ApplyResult.of("changed");
    }

    ReservationResult remove(long storeId, UUID reservationId, String rawEmail) {
        return close(storeId, reservationId, rawEmail, "REMOVE");
    }

    ReservationResult confirm(long storeId, UUID reservationId, String rawEmail, boolean applied) {
        if (!applied) {
            return close(storeId, reservationId, rawEmail, "CONFIRM_FAILED");
        }
        var found = ownedReservation(storeId, reservationId, rawEmail);
        if (found.isEmpty()) {
            return ReservationResult.of("not_found");
        }
        var reservation = found.get();
        if ("CONSUMED".equals(reservation.state())) {
            return new ReservationResult("consumed", reservationId, null);
        }
        if (reservation.closed()) {
            return new ReservationResult("removed", reservationId, null);
        }
        store.audit(storeId, reservation.generation(), reservationId, null, "CONFIRMED",
                reservation.discount(), reservation.currency(), null);
        return new ReservationResult("confirmed", reservationId, null);
    }

    private ReservationResult close(long storeId, UUID reservationId, String rawEmail, String event) {
        var found = ownedReservation(storeId, reservationId, rawEmail);
        if (found.isEmpty()) {
            return ReservationResult.of("not_found");
        }
        var reservation = found.get();
        if ("CONSUMED".equals(reservation.state())) {
            return new ReservationResult("consumed", reservationId, null);
        }
        if (reservation.closed()) {
            return new ReservationResult("removed", reservationId, null);
        }
        var key = new Key(shop(storeId), reservation.generation(), reservationId);
        platform.retireCoupon(key);
        Instant releaseAfter = now().plus(properties.gracePeriod());
        store.startGrace(key, releaseAfter);
        store.audit(storeId, reservation.generation(), reservationId, null, event,
                reservation.discount(), reservation.currency(), null);
        LOG.info("cashback.checkout.remove store={} generation={} reservation={} event={}",
                storeId, reservation.generation(), reservationId, event);
        return new ReservationResult("removed_pending_release", reservationId, releaseAfter);
    }

    private ApplyResult existingReservation(long storeId, UUID requestId) {
        var found = readReservation(storeId, requestId);
        if (found.isEmpty()) {
            return new ApplyResult("pending", requestId, null, null, null, null);
        }
        var reservation = found.get();
        if ("CONSUMED".equals(reservation.state())) {
            return new ApplyResult("consumed", requestId, null, reservation.discount(),
                    reservation.currency(), reservation.expiresAt());
        }
        if (reservation.closed()) {
            return ApplyResult.of("changed");
        }
        if (reservation.coupon() != null && reservation.expiresAt().isAfter(now())) {
            return new ApplyResult("coupon_issued", requestId, reservation.coupon(), reservation.discount(),
                    reservation.currency(), reservation.expiresAt());
        }
        return new ApplyResult("pending", requestId, null, reservation.discount(),
                reservation.currency(), reservation.expiresAt());
    }

    private Optional<StoredReservation> ownedReservation(long storeId, UUID reservationId, String rawEmail) {
        String email = CashbackWallet.normalizedEmail(rawEmail);
        if (email == null || reservationId == null) {
            return Optional.empty();
        }
        var found = readReservation(storeId, reservationId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        var reservation = found.get();
        if (reservation.emailHash() != null) {
            return emailHash(email).equals(reservation.emailHash()) ? found : Optional.empty();
        }
        var installation = new Installation(oauth.clientId(), storeId, reservation.generation());
        return resolveBuyer(installation, email)
                .filter(buyer -> buyer == reservation.customerId()).map(buyer -> reservation);
    }

    private Optional<StoredReservation> readReservation(long storeId, UUID reservationId) {
        return db.query("""
                SELECT generation, customer_id, state, coupon_closed_at, buyer_email_hash, discount_amount,
                    currency, coupon_expires_at, coupon_reference
                FROM cashback_redemptions
                WHERE client_id = ? AND store_id = ? AND reservation_id = ? AND checkout_cart IS NOT NULL
                """, (row, index) -> new StoredReservation(row.getLong("generation"), row.getLong("customer_id"),
                        row.getString("state"), row.getObject("coupon_closed_at") != null,
                        hashHex(row, "buyer_email_hash"), row.getBigDecimal("discount_amount"),
                        row.getString("currency"),
                        row.getObject("coupon_expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        text(row, "coupon_reference")),
                oauth.clientId(), storeId, reservationId.toString()).stream().findFirst();
    }

    private Optional<StoredQuote> readQuote(long storeId, UUID quoteId) {
        return db.query("""
                SELECT generation, customer_id, buyer_email_hash, checkout_cart, checkout_session, currency,
                    eligible_base, applicable_amount, expires_at, consumed_at, consumed_by_request
                FROM cashback_checkout_quotes
                WHERE client_id = ? AND store_id = ? AND quote_id = ?
                """, (row, index) -> new StoredQuote(row.getLong("generation"), row.getLong("customer_id"),
                        hashHex(row, "buyer_email_hash"), text(row, "checkout_cart"), text(row, "checkout_session"),
                        row.getString("currency"), row.getBigDecimal("eligible_base"),
                        row.getBigDecimal("applicable_amount"),
                        row.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        row.getObject("consumed_at", LocalDateTime.class) == null ? null
                                : row.getObject("consumed_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        row.getString("consumed_by_request")),
                oauth.clientId(), storeId, quoteId.toString()).stream().findFirst();
    }

    private Optional<CurrentInstallation> currentInstallation(long storeId) {
        return db.query("""
                SELECT generation, scopes, widget_paused_generation FROM cashback_installations
                WHERE client_id = ? AND store_id = ? AND revoked_at IS NULL
                """, (row, index) -> {
                    long generation = row.getLong("generation");
                    Long paused = row.getObject("widget_paused_generation", Long.class);
                    return new CurrentInstallation(new Installation(oauth.clientId(), storeId, generation),
                            row.getString("scopes"), paused != null && paused == generation);
                }, oauth.clientId(), storeId).stream().findFirst();
    }

    private boolean canRedeem(CurrentInstallation current) {
        var scopes = List.of(current.scopes().split(","));
        return !current.widgetPaused() && scopes.contains("write_coupons")
                && CashbackOrderQueue.canReadOrders(current.scopes());
    }

    private Optional<Long> resolveBuyer(Installation installation, String email) {
        var buyers = db.queryForList("""
                SELECT DISTINCT c.customer_id FROM cashback_credits c
                WHERE c.client_id = ? AND c.store_id = ? AND c.generation = ? AND c.customer_email = ?
                  AND c.customer_email = (SELECT newer.customer_email FROM cashback_credits newer
                      WHERE newer.client_id = c.client_id AND newer.store_id = c.store_id
                        AND newer.generation = c.generation AND newer.customer_id = c.customer_id
                        AND newer.customer_email IS NOT NULL
                      ORDER BY newer.paid_at DESC, newer.order_id DESC LIMIT 1)
                LIMIT 2
                """, Long.class, installation.clientId(), installation.storeId(), installation.generation(), email);
        return buyers.size() == 1 ? Optional.of(buyers.getFirst()) : Optional.empty();
    }

    private Shop shop(long storeId) {
        return new Shop(Kind.NUVEMSHOP, oauth.clientId(), Long.toString(storeId));
    }

    static String emailHash(String normalizedEmail) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalizedEmail.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("Hash de e-mail indisponível", ex);
        }
    }

    private static Currency currency(String code) {
        if (code == null || !code.matches("[A-Z]{3}")) {
            return null;
        }
        try {
            return Currency.getInstance(code);
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return null;
        }
    }

    private static BigDecimal floorMoney(BigDecimal value, Currency currency) {
        int digits = Math.max(0, currency.getDefaultFractionDigits());
        return value.setScale(digits, java.math.RoundingMode.DOWN);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(ResultSet row, String column) throws SQLException {
        byte[] value = row.getBytes(column);
        return value == null ? null : new String(value, StandardCharsets.UTF_8);
    }

    private static String hashHex(ResultSet row, String column) throws SQLException {
        byte[] value = row.getBytes(column);
        return value == null ? null : HexFormat.of().formatHex(value);
    }
}
