package br.com.nuvemcustomfields.cashback;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Wiring for etapa 2c (SES transport + suppression).
 *
 * <p>Suppression/feedback beans always exist so unsubscribe links and SES
 * bounce/complaint ingestion keep working while sending is paused. The
 * transport itself only exists with {@code cashback.notifications.ses.enabled=true}
 * (default off, no bundled credential) and fails fast when enabled but
 * incompletely configured. The delivery scheduler additionally requires
 * {@code cashback.notifications.enabled} + {@code suppression-ready} + a
 * sender per market (see {@link CashbackNotificationDeliveryConfiguration}).
 */
@Configuration(proxyBeanMethods = false)
class CashbackNotificationTransportConfiguration {

    @Bean
    CashbackNotificationSuppressions cashbackNotificationSuppressions(JdbcTemplate db,
            PlatformTransactionManager manager) {
        return new CashbackNotificationSuppressions(db, manager);
    }

    @Bean
    CashbackNotificationSesFeedback cashbackNotificationSesFeedback(ObjectMapper json,
            CashbackNotificationSesProperties properties, CashbackNotificationSuppressions suppressions) {
        return new CashbackNotificationSesFeedback(json, properties, suppressions, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(name = "cashback.notifications.ses.enabled", havingValue = "true")
    CashbackNotificationDelivery.Transport cashbackNotificationSesTransport(
            CashbackNotificationSesProperties properties, CashbackNotificationSuppressions suppressions) {
        return new CashbackNotificationSesTransport(
                CashbackNotificationSesTransport.smtpSender(properties), properties, suppressions,
                Clock.systemUTC());
    }
}
