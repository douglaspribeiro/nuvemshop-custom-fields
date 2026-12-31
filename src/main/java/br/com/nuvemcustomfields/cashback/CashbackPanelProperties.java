package br.com.nuvemcustomfields.cashback;

import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuração do painel Cashback. O acesso da loja não vem mais daqui:
 * quem concede é o entitlement persistido ({@link CashbackEntitlements}).
 * Resta a flag do painel e as credenciais nominais de ajuste de carteira,
 * que continuam provisionadas fora do banco (só o resumo SHA-256):
 *
 * <pre>
 * cashback.panel.operators.&lt;storeId&gt;.credentials.&lt;operador&gt;.digest
 * cashback.panel.operators.&lt;storeId&gt;.credentials.&lt;operador&gt;.valid-until
 * </pre>
 *
 * A antiga {@code cashback.panel.test-subscriptions} / {@code test-cycles}
 * foi aposentada e é ignorada se ainda estiver no ambiente.
 */
@ConfigurationProperties("cashback.panel")
record CashbackPanelProperties(boolean enabled, Map<Long, StoreOperators> operators) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    CashbackPanelProperties {
        operators = operators == null ? Map.of() : Map.copyOf(operators);
    }

    CashbackPanelProperties(boolean enabled) {
        this(enabled, Map.of());
    }

    record StoreOperators(Map<String, OperatorCredential> credentials) {
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        StoreOperators {
            credentials = credentials == null ? Map.of() : Map.copyOf(credentials);
            var digests = new HashSet<String>();
            credentials.forEach((id, credential) -> {
                if (!id.matches("[a-z0-9][a-z0-9_-]{0,47}") || !digests.add(credential.digest())) {
                    throw new IllegalArgumentException("Credencial nominal Cashback duplicada ou inválida");
                }
            });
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
