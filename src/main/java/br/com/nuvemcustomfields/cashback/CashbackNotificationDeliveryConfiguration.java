package br.com.nuvemcustomfields.cashback;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.notifications.enabled",
        "cashback.notifications.suppression-ready"}, havingValue = "true")
@EnableConfigurationProperties(CashbackNotificationDeliveryConfiguration.Senders.class)
class CashbackNotificationDeliveryConfiguration {
    @Bean
    @ConditionalOnBean(CashbackNotificationDelivery.Transport.class)
    CashbackNotificationDelivery cashbackNotificationDelivery(JdbcTemplate db, PlatformTransactionManager manager,
            CashbackOAuth oauth, CashbackNotificationEmails emails, CashbackNotificationDelivery.Transport transport,
            Senders senders, MeterRegistry metrics) {
        var transactions = new TransactionTemplate(manager);
        return new CashbackNotificationDelivery(new CashbackNotificationQueue(db, transactions, oauth.clientId()),
                emails, transactions, transport, senders.senders(), metrics, Clock.systemUTC());
    }

    @ConfigurationProperties(prefix = "cashback.notifications")
    record Senders(Map<String, String> senders) {
        Senders {
            // Blank entries (unset per-market env vars) mean "no sender for
            // that market" and must not poison the markets that are set.
            var configured = new java.util.HashMap<String, String>();
            if (senders != null) {
                senders.forEach((market, sender) -> {
                    if (sender != null && !sender.isBlank()) {
                        configured.put(market, sender.strip());
                    }
                });
            }
            senders = Map.copyOf(configured);
        }
    }
}
