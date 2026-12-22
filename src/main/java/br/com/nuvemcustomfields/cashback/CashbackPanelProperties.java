package br.com.nuvemcustomfields.cashback;

import java.time.Instant;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("cashback.panel")
record CashbackPanelProperties(boolean enabled, Map<Long, TestSubscription> testSubscriptions) {
    CashbackPanelProperties {
        testSubscriptions = testSubscriptions == null ? Map.of() : Map.copyOf(testSubscriptions);
    }

    record TestSubscription(String clientId, long generation, Instant validUntil) {}
}
