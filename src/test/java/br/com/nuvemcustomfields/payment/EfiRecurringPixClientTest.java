package br.com.nuvemcustomfields.payment;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class EfiRecurringPixClientTest {

    private static final EfiRecurringPixClient.Settings SETTINGS = new EfiRecurringPixClient.Settings(
            true, "client-id", "client-secret", "/tmp/unused.p12", "pix-key", "3550308", true);

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;
        MutableClock(Instant initial) { this.current = new AtomicReference<>(initial); }
        void advance(Duration d) { current.updateAndGet(t -> t.plus(d)); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current.get(); }
    }

    @Test
    void paginatesAllPagesDeduplicatesAndCachesOauthTokenAcrossCalls() {
        var builder = RestClient.builder().baseUrl("https://openfinance-h.api.efipay.com.br");
        var server = MockRestServiceServer.bindTo(builder).build();
        var clock = new MutableClock(Instant.parse("2026-11-29T12:00:00Z"));
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(),
                new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags(), builder.build(), clock);

        // Efí returns a relative cursor even when the first page has fewer results than usual.
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix?inicio=2026-11-27&fim=2026-11-29"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer tok-1"))
                .andRespond(withSuccess("""
                        {
                          "total": 3, "porPagina": 1, "anterior": null,
                          "atual": "/pagamentos/pix?inicio=2026-11-27&fim=2026-11-29&quantidade=1&pagina=1",
                          "proximo": "/pagamentos/pix?inicio=2026-11-27&fim=2026-11-29&quantidade=1&pagina=2",
                          "ultimo": "/pagamentos/pix?inicio=2026-11-27&fim=2026-11-29&quantidade=1&pagina=3",
                          "pagamentos": [
                            {"identificadorPagamento": "urn:1", "idProprio": "req-1", "valor": "19.99", "status": "ativa"}
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix?inicio=2026-11-27&fim=2026-11-29&quantidade=1&pagina=2"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer tok-1"))
                .andRespond(withSuccess("""
                        {
                          "total": 3, "porPagina": 1,
                          "proximo": "/v1/pagamentos-recorrentes/pix?inicio=2026-11-27&fim=2026-11-29&quantidade=1&pagina=3",
                          "pagamentos": [
                            {"identificadorPagamento": "urn:1", "idProprio": "req-1", "valor": "19.99", "status": "ativa"}
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix?inicio=2026-11-27&fim=2026-11-29&quantidade=1&pagina=3"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer tok-1"))
                .andRespond(withSuccess("""
                        {
                          "total": 3, "porPagina": 1, "proximo": null,
                          "pagamentos": [
                            {"identificadorPagamento": "urn:2", "idProprio": "req-2", "valor": "59.90", "status": "ativa"}
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        var items = client.list(LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 29));
        assertThat(items).hasSize(2);
        assertThat(items.get(0).path("idProprio").asText()).isEqualTo("req-1");
        assertThat(items.get(1).path("idProprio").asText()).isEqualTo("req-2");
        server.verify();
    }

    @Test
    void distinguishesPaymentNotFoundFromOtherProviderErrors() {
        var builder = RestClient.builder().baseUrl("https://openfinance-h.api.efipay.com.br");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(),
                new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags(), builder.build(), Clock.systemUTC());
        String list = "https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix?inicio=2026-11-27&fim=2026-11-29";
        String cancel = "https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix/urn%3Aefi%3A123/cancelar";
        String absent = "{\"nome\":\"pagamento_nao_encontrado\",\"mensagem\":\"Nenhum pagamento encontrado\"}";
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(list)).andRespond(withStatus(HttpStatus.NOT_FOUND).body(absent));
        server.expect(requestTo(cancel)).andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).body(absent));
        server.expect(requestTo(cancel)).andRespond(withStatus(HttpStatus.NOT_FOUND).body("{\"nome\":\"rota_nao_encontrada\"}"));
        server.expect(requestTo(cancel)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body(absent));

        assertThatThrownBy(() -> client.list(LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 29)))
                .isInstanceOf(EfiRecurringPixClient.PaymentNotFound.class);
        assertThatThrownBy(() -> client.cancel("urn:efi:123")).isInstanceOf(EfiRecurringPixClient.PaymentNotFound.class);
        assertThatThrownBy(() -> client.cancel("urn:efi:123")).isExactlyInstanceOf(PaymentGatewayException.class);
        assertThatThrownBy(() -> client.cancel("urn:efi:123")).isExactlyInstanceOf(PaymentGatewayException.class);
        server.verify();
    }

    @Test
    void rejectsCursorOutsideTheEfiOrigin() {
        var builder = RestClient.builder().baseUrl("https://openfinance-h.api.efipay.com.br");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(),
                new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags(), builder.build(), Clock.systemUTC());
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix?inicio=2026-11-27&fim=2026-11-29"))
                .andRespond(withSuccess("""
                        {"pagamentos": [], "proximo": "https://other.example/v1/pagamentos-recorrentes/pix?pagina=2"}
                        """, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.list(LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 29)))
                .isInstanceOf(PaymentGatewayException.class).hasMessageContaining("paginação");
        server.verify();
    }

    @Test
    void cachesParticipantsWithinTtlAndRefreshesExpiredTokenAndParticipants() {
        var builder = RestClient.builder().baseUrl("https://openfinance-h.api.efipay.com.br");
        var server = MockRestServiceServer.bindTo(builder).build();
        var clock = new MutableClock(Instant.parse("2026-11-29T12:00:00Z"));
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(),
                new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags(), builder.build(), clock);

        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/participantes?modalidade=pagamentos"))
                .andExpect(header("Authorization", "Bearer tok-1"))
                .andRespond(withSuccess("{\"participantes\":[{\"identificador\":\"b1\",\"nome\":\"Banco 1\"}]}", MediaType.APPLICATION_JSON));

        // First call loads from API, second call within TTL hits cache
        assertThat(client.participants().path("participantes").get(0).path("nome").asText()).isEqualTo("Banco 1");
        clock.advance(Duration.ofMinutes(10));
        assertThat(client.participants().path("participantes").get(0).path("nome").asText()).isEqualTo("Banco 1");

        // Advance past participants TTL (20m) and token TTL (4m): must refresh both
        server.verify();
        server.reset();
        clock.advance(Duration.ofMinutes(15));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-2\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/participantes?modalidade=pagamentos"))
                .andExpect(header("Authorization", "Bearer tok-2"))
                .andRespond(withSuccess("{\"participantes\":[{\"identificador\":\"b2\",\"nome\":\"Banco 2\"}]}", MediaType.APPLICATION_JSON));

        assertThat(client.participants().path("participantes").get(0).path("nome").asText()).isEqualTo("Banco 2");
        server.verify();
    }

    @Test
    void retriesOnceWithFreshOauthTokenOn401() {
        var builder = RestClient.builder().baseUrl("https://openfinance-h.api.efipay.com.br");
        var server = MockRestServiceServer.bindTo(builder).build();
        var clock = new MutableClock(Instant.parse("2026-11-29T12:00:00Z"));
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(),
                new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags(), builder.build(), clock);

        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-stale\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/participantes?modalidade=pagamentos"))
                .andExpect(header("Authorization", "Bearer tok-stale"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-fresh\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/participantes?modalidade=pagamentos"))
                .andExpect(header("Authorization", "Bearer tok-fresh"))
                .andRespond(withSuccess("{\"participantes\":[{\"identificador\":\"b1\",\"nome\":\"Banco Refreshed\"}]}", MediaType.APPLICATION_JSON));

        assertThat(client.participants().path("participantes").get(0).path("nome").asText()).isEqualTo("Banco Refreshed");
        server.verify();
    }

    @Test
    void mapsPost4xxToRequestRejected() {
        var builder = RestClient.builder().baseUrl("https://openfinance-h.api.efipay.com.br");
        var server = MockRestServiceServer.bindTo(builder).build();
        var clock = new MutableClock(Instant.parse("2026-11-29T12:00:00Z"));
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(),
                new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags(), storesWithCountry("BR"), builder.build(), clock);

        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/oauth/token"))
                .andRespond(withSuccess("{\"access_token\":\"tok-1\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://openfinance-h.api.efipay.com.br/v1/pagamentos-recorrentes/pix"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY).body("{\"mensagem\":\"invalido\"}").contentType(MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.start(99L, UUID.randomUUID(), "12345678901", "bank-1",
                new BigDecimal("19.99"), LocalDate.of(2026, 11, 30)))
                .isInstanceOf(EfiRecurringPixClient.RequestRejected.class);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"AR,true", "MX,true", "CL,true", "CO,true", ",true", "BR,false"})
    void deniesConsentBeforeCallingProvider(String country, boolean enabled) {
        var transport = mock(RestClient.class);
        var release = new ReleaseFlagFixture();
        release.set(SCHEDULED_PIX_ENROLLMENT, enabled);
        var client = new EfiRecurringPixClient(SETTINGS, new ObjectMapper(), release.flags(),
                storesWithCountry(country), transport, null);
        assertThatThrownBy(() -> client.start(99L, UUID.randomUUID(), "12345678901", "bank-1",
                new BigDecimal("19.99"), LocalDate.of(2026, 11, 30))).isInstanceOf(PaymentGatewayException.class);
        verifyNoInteractions(transport);
    }

    @Test
    void deniesConsentWithoutResolvedStoreOrRepository() {
        var transport = mock(RestClient.class);
        var features = new ReleaseFlagFixture(SCHEDULED_PIX_ENROLLMENT).flags();
        var stores = mock(StoreRepository.class);
        for (var client : new EfiRecurringPixClient[]{
                new EfiRecurringPixClient(SETTINGS, new ObjectMapper(), features, transport, null),
                new EfiRecurringPixClient(SETTINGS, new ObjectMapper(), features, stores, transport, null)}) {
            assertThatThrownBy(() -> client.start(99L, UUID.randomUUID(), "12345678901", "bank-1",
                    new BigDecimal("19.99"), LocalDate.of(2026, 11, 30))).isInstanceOf(PaymentGatewayException.class);
        }
        verifyNoInteractions(transport);
    }

    private static StoreRepository storesWithCountry(String country) {
        var store = new Store();
        store.setStoreId(99L);
        store.setStoreCountryCode(country);
        var stores = mock(StoreRepository.class);
        when(stores.findByStoreId(99L)).thenReturn(Optional.of(store));
        return stores;
    }
}
