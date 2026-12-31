package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackCheckoutController.QuoteRequest;
import br.com.nuvemcustomfields.cashback.CashbackCheckoutService.QuoteResult;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class CashbackCheckoutControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private final CashbackCheckoutService service = mock(CashbackCheckoutService.class);
    private final CashbackCheckoutProperties properties = new CashbackCheckoutProperties(true, Set.of(991L),
            "s".repeat(32), null, null, Duration.ofMinutes(30), Duration.ofMinutes(5),
            Duration.ofMinutes(60), Duration.ofDays(3), 2, null);
    private final CashbackCheckoutController controller = new CashbackCheckoutController(service, properties,
            new CashbackCheckoutRateLimiter(Clock.fixed(NOW, ZoneOffset.UTC), 2));
    private final QuoteRequest body = new QuoteRequest(991L, "comprador@example.com", "80", "cart", "session",
            "BRL", "100.00");

    @Test
    void quoteReturnsMinorAmountsWithRestrictedCorsAndNoStore() {
        when(service.quote(eq(991L), any(), any(), any(), any(), eq("BRL"), any())).thenReturn(new QuoteResult(
                true, UUID.randomUUID(), "BRL", new BigDecimal("50.00"), new BigDecimal("20.00"),
                new BigDecimal("30.00"), NOW.plusSeconds(300), "#111111"));
        var request = request("https://loja.nuvemshop.com.br");

        var response = controller.quote(body, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("status", "available")
                .containsEntry("applicable", "20.00").containsEntry("applicableMinor", "2000")
                .containsEntry("remainingMinor", "3000");
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
                .isEqualTo("https://loja.nuvemshop.com.br");
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }

    @Test
    void disallowedOriginIsRejectedBeforeTheService() {
        var response = controller.quote(body, request("https://evil.example.com"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).containsEntry("status", "unavailable");
        verify(service, never()).quote(any(Long.class), any(), any(), any(), any(), any(), any());
    }

    @Test
    void rateLimitIsPerStoreEmailAndAddress() {
        when(service.quote(eq(991L), any(), any(), any(), any(), eq("BRL"), any()))
                .thenReturn(QuoteResult.unavailable("BRL"));

        assertThat(controller.quote(body, request(null)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(controller.quote(body, request(null)).getStatusCode()).isEqualTo(HttpStatus.OK);
        var limited = controller.quote(body, request(null));
        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getBody()).containsEntry("status", "rate_limited");
        assertThat(limited.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("60");
    }

    @Test
    void storageFailureIsUniformUnavailableWithoutLeakingBalance() {
        when(service.quote(eq(991L), any(), any(), any(), any(), eq("BRL"), any()))
                .thenThrow(new DataAccessResourceFailureException("down"));

        var response = controller.quote(body, request(null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsOnlyKeys("status").containsEntry("status", "unavailable");
    }

    @Test
    void preflightOnlyForAllowedOrigins() {
        assertThat(controller.preflight(request("https://loja.mitiendanube.com")).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.preflight(request("http://loja.nuvemshop.com.br")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.preflight(request(null)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private MockHttpServletRequest request(String origin) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.10");
        if (origin != null) {
            request.addHeader(HttpHeaders.ORIGIN, origin);
        }
        return request;
    }
}
