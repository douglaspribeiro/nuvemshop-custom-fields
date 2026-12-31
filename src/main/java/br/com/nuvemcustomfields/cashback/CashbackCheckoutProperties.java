package br.com.nuvemcustomfields.cashback;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Etapa 2b checkout redemption. Disabled by default; even when enabled only allowlisted pilot
 * stores whose installation granted the final scopes (including write_coupons) can redeem.
 * Caps are pilot guardrails against the weak email identity (spike 2a) and are denominated in
 * the store currency.
 */
@ConfigurationProperties("cashback.checkout")
record CashbackCheckoutProperties(boolean enabled, Set<Long> allowedStoreIds, String codeSecret,
        BigDecimal maxPerRedemption, BigDecimal maxPerDay, Duration reservationTtl, Duration quoteTtl,
        Duration gracePeriod, Duration latePaymentWindow, int rateLimitPerMinute,
        List<String> allowedOrigins) {

    CashbackCheckoutProperties {
        allowedStoreIds = allowedStoreIds == null ? Set.of() : Set.copyOf(allowedStoreIds);
        codeSecret = codeSecret == null ? "" : codeSecret;
        maxPerRedemption = positive(maxPerRedemption, new BigDecimal("50.00"));
        maxPerDay = positive(maxPerDay, new BigDecimal("100.00"));
        reservationTtl = positive(reservationTtl, Duration.ofMinutes(30));
        quoteTtl = positive(quoteTtl, Duration.ofMinutes(5));
        gracePeriod = positive(gracePeriod, Duration.ofMinutes(60));
        latePaymentWindow = positive(latePaymentWindow, Duration.ofDays(3));
        rateLimitPerMinute = rateLimitPerMinute <= 0 ? 30 : rateLimitPerMinute;
        var origins = allowedOrigins == null ? List.<String>of()
                : allowedOrigins.stream().filter(o -> o != null && !o.isBlank()).map(String::strip).toList();
        allowedOrigins = origins.isEmpty()
                ? List.of("https://*.nuvemshop.com.br", "https://*.tiendanube.com",
                        "https://*.mitiendanube.com")
                : origins;
    }

    private static BigDecimal positive(BigDecimal value, BigDecimal fallback) {
        return value == null || value.signum() <= 0 ? fallback : value;
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }

    boolean pilotStore(long storeId) {
        return enabled && allowedStoreIds.contains(storeId);
    }

    @Override
    public String toString() {
        return "CashbackCheckoutProperties[enabled=" + enabled + ", allowedStoreIds=" + allowedStoreIds
                + ", maxPerRedemption=" + maxPerRedemption + ", maxPerDay=" + maxPerDay + "]";
    }
}
