package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

/**
 * Etapa 2b wiring. Beans exist whenever cashback OAuth+webhooks are on so existing reservations
 * keep conciliating after a flag rollback; new quotes/applies additionally require
 * cashback.checkout.enabled, the pilot allowlist and write_coupons in the installation scopes.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.webhooks.enabled"}, havingValue = "true")
@EnableConfigurationProperties(CashbackCheckoutProperties.class)
class CashbackCheckoutConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackCheckoutConfiguration.class);

    @Bean
    NuvemshopCashbackReservationStore cashbackReservationStore(JdbcTemplate db, CashbackRules rules,
            CashbackOAuth oauth, CashbackCheckoutProperties properties, PlatformTransactionManager manager,
            CashbackEntitlements entitlements) {
        return new NuvemshopCashbackReservationStore(db, rules, oauth.clientId(), Clock.systemUTC(), manager,
                entitlements, properties.reservationTtl(), properties.maxPerRedemption(),
                properties.maxPerDay());
    }

    @Bean
    NuvemshopCashbackCoupons cashbackCoupons(JdbcTemplate db, CashbackOAuth oauth, RestClient.Builder client,
            NuvemshopProperties nuvemshop, CashbackCheckoutProperties properties) {
        if (properties.enabled() && properties.codeSecret().length() < 32) {
            throw new IllegalStateException(
                    "cashback.checkout.code-secret com ao menos 32 caracteres é obrigatório com o resgate ligado.");
        }
        if (properties.enabled() && properties.allowedStoreIds().isEmpty()) {
            LOG.warn("cashback.checkout.enabled_without_allowlist: resgate indisponível para todas as lojas");
        }
        return new NuvemshopCashbackCoupons(db, oauth, CashbackOAuthConfiguration.boundedClient(
                client.clone().defaultHeader("User-Agent", nuvemshop.userAgent())), properties.codeSecret());
    }

    @Bean
    NuvemshopCashbackCheckoutPlatform cashbackCheckoutPlatform(NuvemshopCashbackReservationStore store,
            NuvemshopCashbackCoupons coupons, CashbackCheckoutProperties properties, CashbackOAuth oauth) {
        return new NuvemshopCashbackCheckoutPlatform(store, coupons, properties, Clock.systemUTC(),
                oauth.clientId());
    }

    @Bean
    CashbackCouponReservations cashbackCouponReservations(CashbackCheckoutProperties properties,
            NuvemshopCashbackCheckoutPlatform platform) {
        return new CashbackCouponReservations(properties.enabled(), Clock.systemUTC(),
                Map.of(Kind.NUVEMSHOP, platform));
    }

    @Bean
    CashbackRedemptionSettlement cashbackRedemptionSettlement(NuvemshopCashbackCheckoutPlatform platform) {
        // Settlement stays on for existing reservations even if new redemption is disabled.
        return new CashbackRedemptionSettlement(true, Clock.systemUTC(), Map.of(Kind.NUVEMSHOP, platform));
    }

    @Bean
    CashbackCheckoutService cashbackCheckoutService(JdbcTemplate db, CashbackOAuth oauth,
            CashbackCheckoutProperties properties, CashbackCouponReservations reservations,
            NuvemshopCashbackCheckoutPlatform platform, NuvemshopCashbackReservationStore store) {
        return new CashbackCheckoutService(db, oauth, properties, reservations, platform, store,
                Clock.systemUTC());
    }

    @Bean
    CashbackCheckoutSettlementService cashbackCheckoutSettlementService(
            NuvemshopCashbackReservationStore store, NuvemshopCashbackCoupons coupons,
            NuvemshopCashbackCheckoutPlatform platform, CashbackRedemptionSettlement settlement,
            CashbackCheckoutProperties properties, RestClient.Builder client, NuvemshopProperties nuvemshop) {
        var api = CashbackOAuthConfiguration.boundedClient(
                client.clone().defaultHeader("User-Agent", nuvemshop.userAgent()));
        return new CashbackCheckoutSettlementService(store, coupons, platform, settlement, properties,
                CashbackCheckoutSettlementService.nuvemshopOrders(api), Clock.systemUTC());
    }

    @Bean
    CashbackCheckoutRateLimiter cashbackCheckoutRateLimiter(CashbackCheckoutProperties properties) {
        return new CashbackCheckoutRateLimiter(Clock.systemUTC(), properties.rateLimitPerMinute());
    }

    @Bean
    CashbackCheckoutReconciliationJob cashbackCheckoutReconciliationJob(
            NuvemshopCashbackReservationStore store, CashbackCouponReservations reservations,
            CashbackRedemptionSettlement settlement, ObjectProvider<MeterRegistry> meters) {
        return new CashbackCheckoutReconciliationJob(store, reservations, settlement, Clock.systemUTC(),
                meters.getIfAvailable());
    }
}
