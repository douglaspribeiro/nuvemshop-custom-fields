package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

class ConversionEventsTest {
    @Test
    void conflictingWritesUseAnAtomicNoOpAndDoNotChangeTheOriginalEventTime() {
        var jdbc = mock(JdbcTemplate.class);
        var events = new ConversionEvents(jdbc);
        var id = UUID.randomUUID();
        var at = Instant.parse("2026-10-20T00:00:00Z");
        events.record(1, ConversionEvents.Kind.CLICK, id, at);
        events.record(1, ConversionEvents.Kind.CLICK, id, at.plusSeconds(3600));
        var statements = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(statements.capture(), eq(1L), eq("CLICK"), eq(id.toString()), eq(LocalDateTime.of(2026, 10, 20, 0, 0)));
        verify(jdbc).update(statements.capture(), eq(1L), eq("CLICK"), eq(id.toString()), eq(LocalDateTime.of(2026, 10, 20, 1, 0)));
        assertThat(statements.getAllValues()).allSatisfy(sql -> {
            assertThat(sql).contains("ON DUPLICATE KEY UPDATE event_id = conversion_campaign_events.event_id");
            assertThat(sql.substring(sql.indexOf("ON DUPLICATE"))).doesNotContain("recorded_at");
        });
    }

    @Test
    void usesThePublishedBannerDestinationEvenWhenClickStorageFails() {
        var campaigns = mock(ConversionCampaigns.class);
        var events = mock(ConversionEvents.class);
        var endpoint = new ConversionTelemetryController(campaigns, events, ConversionTestAccess.enabled(), ConversionTestAccess.limiter());
        var eventId = UUID.randomUUID();
        when(campaigns.bannerLink(10, 42, 3)).thenReturn(java.util.Optional.of("https://loja.example/regras"));
        doThrow(new DataAccessResourceFailureException("test"))
                .when(events).record(eq(3L), eq(ConversionEvents.Kind.CLICK), eq(eventId), any());
        var redirect = endpoint.follow(10L, 42L, 3L, eventId, null, new org.springframework.mock.web.MockHttpServletRequest());
        assertThat(redirect.getStatusCode().value()).isEqualTo(303);
        assertThat(redirect.getHeaders().getLocation()).hasToString("https://loja.example/regras");
        assertThat(endpoint.follow(10L, 42L, 3L, eventId, "prefetch", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(204);
        assertThat(endpoint.follow(10L, 99L, 3L, eventId, null, new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void telemetryUnavailabilityIsReportedOutsideTheCartPath() {
        var campaigns = mock(ConversionCampaigns.class);
        var endpoint = new ConversionTelemetryController(campaigns, mock(ConversionEvents.class), ConversionTestAccess.enabled(), ConversionTestAccess.limiter());
        var event = new ConversionEvents.Input(3L, ConversionEvents.Kind.IMPRESSION, UUID.randomUUID());
        doThrow(new DataAccessResourceFailureException("test")).when(campaigns).recordEvent(10, 42, event);
        assertThat(endpoint.event(10L, 42L, event, new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(503);
        assertThat(endpoint.event(10L, 42L, new ConversionEvents.Input(3L, null, null), new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(400);
    }
}
