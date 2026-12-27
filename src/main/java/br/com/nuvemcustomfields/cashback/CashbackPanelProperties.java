package br.com.nuvemcustomfields.cashback;

import java.time.Instant;
import java.util.Map;
import java.util.HashSet;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("cashback.panel")
record CashbackPanelProperties(boolean enabled, Map<Long, TestSubscription> testSubscriptions) {
    CashbackPanelProperties {
        testSubscriptions = testSubscriptions == null ? Map.of() : Map.copyOf(testSubscriptions);
    }

    record TestSubscription(String clientId, long generation, Instant validUntil, boolean walletAdjustments,
                            Map<String, OperatorCredential> operators) {
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        TestSubscription {
            operators = operators == null ? Map.of() : Map.copyOf(operators);
            var digests = new HashSet<String>();
            operators.forEach((id, credential) -> {
                if (!id.matches("[a-z0-9][a-z0-9_-]{0,47}") || !digests.add(credential.digest())) {
                    throw new IllegalArgumentException("Credencial nominal Cashback duplicada ou inválida");
                }
            });
        }

        TestSubscription(String clientId, long generation, Instant validUntil) {
            this(clientId, generation, validUntil, false, Map.of());
        }
    }

    record OperatorCredential(String digest, Instant validUntil) {
        OperatorCredential {
            if (digest == null || !digest.matches("[a-f0-9]{64}") || validUntil == null) {
                throw new IllegalArgumentException("Configuração de credencial nominal Cashback inválida");
            }
        }

        @Override
        public String toString() {
            return "OperatorCredential[validUntil=" + validUntil + "]";
        }
    }
}
