package br.com.nuvemcustomfields.cashback;

import java.time.Instant;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("cashback.panel")
record CashbackPanelProperties(boolean enabled, Map<Long, TestSubscription> testSubscriptions,
                               Map<Long, TestCycle> testCycles) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    CashbackPanelProperties {
        testSubscriptions = testSubscriptions == null ? Map.of() : Map.copyOf(testSubscriptions);
        testCycles = testCycles == null ? Map.of() : Map.copyOf(testCycles);
    }

    CashbackPanelProperties(boolean enabled, Map<Long, TestSubscription> testSubscriptions) {
        this(enabled, testSubscriptions, Map.of());
    }

    record TestCycle(String clientId, long generation, Instant start, Instant end, Long creditLimit) {
        boolean matches(CashbackOAuth.Installation scope, Instant now) {
            return scope.clientId().equals(clientId) && scope.generation() == generation && creditLimit != null && creditLimit >= 0
                    && start != null && end != null && !now.isBefore(start) && now.isBefore(end);
        }
    }

    record TestSubscription(String clientId, long generation, Instant validUntil, boolean walletAdjustments) {
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        TestSubscription {}

        TestSubscription(String clientId, long generation, Instant validUntil) {
            this(clientId, generation, validUntil, false);
        }
    }
}
