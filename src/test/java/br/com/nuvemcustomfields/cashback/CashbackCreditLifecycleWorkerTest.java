package br.com.nuvemcustomfields.cashback;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

class CashbackCreditLifecycleWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private final CashbackLedger ledger = mock(CashbackLedger.class);
    private final CashbackCreditLifecycleWorker worker =
            new CashbackCreditLifecycleWorker(ledger, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void drainsDueCreditsAndStopsWhenTheQueueIsEmpty() {
        when(ledger.advanceNext(NOW)).thenReturn(true, true, false);

        worker.processDueCredits();

        verify(ledger, times(3)).advanceNext(NOW);
    }

    @Test
    void boundsEachTickWhenMoreCreditsAreDue() {
        when(ledger.advanceNext(NOW)).thenReturn(true);

        worker.processDueCredits();

        verify(ledger, times(50)).advanceNext(NOW);
    }

    @Test
    void schedulesLifecycleOnlyWithTheExplicitCreditFlag() {
        var oauth = mock(CashbackOAuth.class);
        when(oauth.clientId()).thenReturn("721");
        var context = new ApplicationContextRunner()
                .withUserConfiguration(CashbackWebhookConfiguration.class)
                .withPropertyValues("cashback.oauth.enabled=true", "cashback.webhooks.enabled=true")
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(CashbackRules.class, () -> mock(CashbackRules.class))
                .withBean(CashbackEntitlements.class, () -> mock(CashbackEntitlements.class))
                .withBean(CashbackOAuth.class, () -> oauth)
                .withBean(NuvemshopProperties.class, () -> mock(NuvemshopProperties.class))
                .withBean(RestClient.Builder.class, RestClient::builder);

        context.run(application -> org.assertj.core.api.Assertions.assertThat(application)
                .doesNotHaveBean(CashbackCreditLifecycleWorker.class));
        context.withPropertyValues("cashback.credits.enabled=true")
                .run(application -> org.assertj.core.api.Assertions.assertThat(application)
                        .hasSingleBean(CashbackCreditLifecycleWorker.class));
    }
}
