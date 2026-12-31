package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class CashbackNotificationTransportConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(CashbackNotificationTransportConfiguration.class)
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(ObjectMapper.class, ObjectMapper::new);

    private ApplicationContextRunner withProperties(CashbackNotificationSesProperties properties) {
        return context.withBean(CashbackNotificationSesProperties.class, () -> properties);
    }

    @Test
    void transportIsOffByDefaultButSuppressionBeansExist() {
        withProperties(new CashbackNotificationSesProperties(false, null, 587, null, null, null, null, 0, 0, 0))
                .run(app -> {
            assertThat(app).doesNotHaveBean(CashbackNotificationDelivery.Transport.class);
            assertThat(app).hasSingleBean(CashbackNotificationSuppressions.class);
            assertThat(app).hasSingleBean(CashbackNotificationSesFeedback.class);
        });
    }

    @Test
    void transportExistsOnlyWhenExplicitlyEnabledAndConfigured() {
        withProperties(new CashbackNotificationSesProperties(true, "email-smtp.example.test", 587,
                        "user", "secret", "cashback-config", "https://app.example.test", 0, 0, 0))
                .withPropertyValues("cashback.notifications.ses.enabled=true")
                .run(app -> assertThat(app).hasSingleBean(CashbackNotificationDelivery.Transport.class));
    }

    @Test
    void enabledButIncompleteConfigurationFailsFast() {
        withProperties(new CashbackNotificationSesProperties(true, null, 587, null, null, null, null, 0, 0, 0))
                .withPropertyValues("cashback.notifications.ses.enabled=true")
                .run(app -> assertThat(app).hasFailed());
    }

    @Test
    void unsubscribeGetOnlyConfirmsAndPostSuppresses() {
        var suppressions = mock(CashbackNotificationSuppressions.class);
        var controller = new CashbackNotificationUnsubscribeController(suppressions);
        String token = "A".repeat(43);
        when(suppressions.unsubscribe(org.mockito.ArgumentMatchers.eq(token), org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);

        assertThat(controller.confirm(token).getStatusCode()).isEqualTo(HttpStatus.OK);
        org.mockito.Mockito.verifyNoInteractions(suppressions);
        assertThat(controller.unsubscribe(token).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(controller.unsubscribe("B".repeat(43)).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
