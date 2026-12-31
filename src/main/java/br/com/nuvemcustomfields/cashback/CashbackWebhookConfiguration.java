package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.webhooks.enabled"}, havingValue = "true")
class CashbackWebhookConfiguration {
    @Bean
    CashbackLedger cashbackLedger(JdbcTemplate db, CashbackRules rules, CashbackOAuth oauth,
                                  CashbackEntitlements entitlements) {
        return new CashbackLedger(db, rules, oauth.clientId(), entitlements);
    }

    @Bean
    @ConditionalOnProperty(name = "cashback.credits.enabled", havingValue = "true")
    CashbackCreditLifecycleWorker cashbackCreditLifecycleWorker(CashbackLedger ledger) {
        return new CashbackCreditLifecycleWorker(ledger, Clock.systemUTC());
    }

    @Bean
    CashbackOrderQueue cashbackOrderQueue(JdbcTemplate db, CashbackOAuth oauth, CashbackLedger ledger) {
        return new CashbackOrderQueue(db, Clock.systemUTC(), oauth.clientId(), ledger);
    }

    @Bean
    CashbackOrderWorker cashbackOrderWorker(CashbackOrderQueue queue, CashbackOAuth oauth, JdbcTemplate db,
            RestClient.Builder client, NuvemshopProperties nuvemshop,
            @Value("${cashback.credits.enabled:false}") boolean creditsEnabled,
            org.springframework.beans.factory.ObjectProvider<CashbackCheckoutSettlementService> settlement) {
        var clock = Clock.systemUTC();
        var source = new NuvemshopCashbackOrders(oauth, CashbackOAuthConfiguration.boundedClient(
                client.clone().defaultHeader("User-Agent", nuvemshop.userAgent())), clock, db);
        return new CashbackOrderWorker(queue, source, clock, creditsEnabled, settlement.getIfAvailable());
    }

    @Bean
    CashbackWebhookProvisions cashbackWebhookProvisions(JdbcTemplate db, CashbackOAuth oauth) {
        return new CashbackWebhookProvisions(db, Clock.systemUTC(), oauth.clientId());
    }

    @Bean
    CashbackWebhookProvisioner cashbackWebhookProvisioner(CashbackWebhookProvisions provisions, CashbackOAuth oauth,
            RestClient.Builder client, NuvemshopProperties nuvemshop) {
        return new CashbackWebhookProvisioner(provisions, oauth, CashbackOAuthConfiguration.boundedClient(
                client.clone().defaultHeader("User-Agent", nuvemshop.userAgent())), Clock.systemUTC());
    }
}
