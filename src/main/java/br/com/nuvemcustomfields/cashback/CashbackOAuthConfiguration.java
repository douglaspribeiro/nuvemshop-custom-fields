package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "cashback.oauth.enabled", havingValue = "true")
class CashbackOAuthConfiguration {
    @Bean
    CashbackOAuth cashbackOAuth(JdbcTemplate db, RestClient.Builder client, NuvemshopProperties primary,
            CashbackEntitlements entitlements,
            @Value("${restock.client-id:}") String restockId,
            @Value("${complements.installation.client-id:}") String complementsId,
            @Value("${cashback.oauth.client-id}") String clientId,
            @Value("${cashback.oauth.client-secret}") String secret,
            @Value("${cashback.oauth.public-origin}") URI origin,
            @Value("${cashback.oauth.token-key}") String tokenKey,
            @Value("${cashback.oauth.expected-scopes:}") String expectedScopes) {
        if (clientId.equals(primary.clientId().strip()) || clientId.equals(restockId.strip())
                || clientId.equals(complementsId.strip())) {
            throw new IllegalArgumentException("Cashback exige um ID de app próprio.");
        }
        var random = new SecureRandom();
        return new CashbackOAuth(db, boundedClient(client), Clock.systemUTC(), random,
                clientId, secret, origin, expectedScopes, new CashbackTokenEncryption(tokenKey, random),
                entitlements);
    }

    @Bean
    CashbackNotificationEmails cashbackNotificationEmails(JdbcTemplate db, CashbackOAuth oauth, NuvemshopApiClient api) {
        return new CashbackNotificationEmails(db, oauth, api);
    }

    @Bean
    CashbackRules cashbackRules(JdbcTemplate db, CashbackOAuth oauth,
                                CashbackEarnOnRedemptionPolicy earnOnRedemption) {
        return new CashbackRules(db, Clock.systemUTC(), oauth.clientId(), earnOnRedemption);
    }

    @Bean
    CashbackWallet cashbackWallet(JdbcTemplate db, CashbackPanelAccess access) {
        return new CashbackWallet(db, Clock.systemUTC(), access);
    }

    @Bean
    CashbackOperatorSession cashbackOperatorSession(CashbackPanelProperties properties,
                                                    CashbackEntitlements entitlements) {
        return new CashbackOperatorSession(properties, entitlements, Clock.systemUTC());
    }

    static RestClient boundedClient(RestClient.Builder client) {
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        return client.clone().requestFactory(requestFactory).build();
    }
}
