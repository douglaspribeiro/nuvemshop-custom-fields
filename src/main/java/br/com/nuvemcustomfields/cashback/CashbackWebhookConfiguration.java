package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.webhooks.enabled"}, havingValue = "true")
class CashbackWebhookConfiguration {
    @Bean
    CashbackOrderQueue cashbackOrderQueue(JdbcTemplate db, CashbackOAuth oauth) {
        return new CashbackOrderQueue(db, Clock.systemUTC(), oauth.clientId());
    }

    @Bean
    CashbackOrderWorker cashbackOrderWorker(CashbackOrderQueue queue, CashbackOAuth oauth,
            RestClient.Builder client, NuvemshopProperties nuvemshop) {
        return new CashbackOrderWorker(queue, oauth, CashbackOAuthConfiguration.boundedClient(
                client.clone().defaultHeader("User-Agent", nuvemshop.userAgent())), Clock.systemUTC());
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
