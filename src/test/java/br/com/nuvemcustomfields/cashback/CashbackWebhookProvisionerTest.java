package br.com.nuvemcustomfields.cashback;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Credential;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackWebhookProvisions.Provision;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class CashbackWebhookProvisionerTest {
    private static final String URL = "https://api.nuvemshop.com.br/2025-03/991/webhooks";
    private static final String CURRENT = "https://cashback.test/cashback/webhooks/orders/new";
    private static final String OLD = "https://cashback.test/cashback/webhooks/orders/old";
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Provision WORK = new Provision(991, 2, CURRENT, 1, "lease");
    private static final Credential CREDENTIAL = new Credential("protected", "read_orders", null);
    private final CashbackWebhookProvisions provisions = mock(CashbackWebhookProvisions.class);
    private final CashbackOAuth oauth = mock(CashbackOAuth.class);
    private final RestClient.Builder client = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    private final CashbackWebhookProvisioner worker = new CashbackWebhookProvisioner(provisions, oauth, client.build(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setup() {
        when(provisions.claim()).thenReturn(Optional.of(WORK));
        when(provisions.credential(WORK)).thenReturn(Optional.of(CREDENTIAL));
        when(provisions.previousRoutes(WORK)).thenReturn(List.of(OLD));
        when(oauth.orderCredential(991, "protected")).thenReturn("cashback-token");
    }

    @Test
    void createsAllTopicsOnceAndRecognizesThemOnTheNextRun() {
        list(1, "[]");
        long id = 0;
        for (String event : CashbackWebhookProvisioner.EVENTS) {
            create(event, entry(++id, event, CURRENT));
        }
        list(1, currentList());
        worker.provisionNext();
        worker.provisionNext();
        verify(provisions, org.mockito.Mockito.times(2)).finish(WORK, null);
        server.verify();
    }

    @Test
    void reinstallsMissingTopicsAndRemovesOnlyRecordedPreviousRoutesAfterCreation() {
        list(1, """
                [%s,%s,%s,%s]
                """.formatted(entry(8, "order/paid", OLD), entry(20, "order/updated", CURRENT),
                entry(9, "product/updated", OLD), entry(10, "order/paid", "https://other.test/tenant")));
        create("order/created", entry(21, "order/created", CURRENT));
        create("order/paid", entry(22, "order/paid", CURRENT));
        create("order/cancelled", entry(23, "order/cancelled", CURRENT));
        create("app/uninstalled", entry(24, "app/uninstalled", CURRENT));
        server.expect(requestTo(URL + "/8")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        worker.provisionNext();
        verify(provisions).finish(WORK, null);
        server.verify();
    }

    @Test
    void stopsWritingAfterGenerationChanges() {
        when(provisions.credential(WORK)).thenReturn(Optional.of(CREDENTIAL), Optional.of(CREDENTIAL), Optional.empty());
        list(1, "[]");
        worker.provisionNext();
        verify(provisions, never()).finish(WORK, null);
        server.verify();
    }

    @Test
    void waitsForTheRateLimitBeforeRetryingAnIncompleteProvision() {
        list(1, "[]");
        create("order/created", entry(1, "order/created", CURRENT));
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "90"));
        list(1, "[" + entry(1, "order/created", CURRENT) + "]");
        create("order/paid", entry(2, "order/paid", CURRENT));
        create("order/updated", entry(3, "order/updated", CURRENT));
        create("order/cancelled", entry(4, "order/cancelled", CURRENT));
        create("app/uninstalled", entry(5, "app/uninstalled", CURRENT));
        worker.provisionNext();
        worker.provisionNext();
        verify(provisions).finish(WORK, new Failure("RATE_LIMIT", true, NOW.plusSeconds(90)));
        verify(provisions).finish(WORK, null);
        server.verify();
    }

    @Test
    void defersBeforeCreatingTopicsWhenAnOrderReadSetsThePauseAfterListing() {
        pauseAfterListing();
        list(1, "[]");
        worker.provisionNext();
        verifyDeferral();
    }

    @Test
    void defersBeforeRemovingTopicsWhenAnOrderReadSetsThePauseAfterListing() {
        pauseAfterListing();
        String current = currentList();
        list(1, current.substring(0, current.length() - 1) + "," + entry(8, "order/paid", OLD) + "]");
        worker.provisionNext();
        verifyDeferral();
    }

    @Test
    void defersBeforeReadingTheNextPageWhenAnOrderReadSetsThePause() {
        pauseAfterListing();
        server.expect(requestTo(URL + "?page=1&per_page=100"))
                .andRespond(withSuccess(currentList(), MediaType.APPLICATION_JSON).header("Link", "<next>; rel=\"next\""));
        worker.provisionNext();
        verifyDeferral();
    }

    @Test
    void aMissingOrderScopeDoesNotCallProvider() {
        when(provisions.credential(WORK)).thenReturn(Optional.of(new Credential("protected", "read_products", null)));
        worker.provisionNext();
        verify(provisions).finish(WORK, new Failure("MISSING_ORDER_SCOPE", false, null));
        server.verify();
    }

    @Test
    void aFailedPageCannotJustifyCreatingOrDeletingSubscriptions() {
        server.expect(requestTo(URL + "?page=1&per_page=100"))
                .andRespond(withSuccess(currentList(), MediaType.APPLICATION_JSON).header("Link", "<next>; rel=\"next\""));
        server.expect(requestTo(URL + "?page=2&per_page=100")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        worker.provisionNext();
        verify(provisions).finish(WORK, new Failure("WEBHOOK_UNAVAILABLE", true, null));
        server.verify();
    }

    private static String currentList() {
        return CashbackWebhookProvisioner.EVENTS.stream()
                .map(event -> entry(CashbackWebhookProvisioner.EVENTS.indexOf(event) + 1, event, CURRENT))
                .collect(Collectors.joining(",", "[", "]"));
    }

    private void pauseAfterListing() {
        var paused = new Credential("protected", "read_orders", NOW.plusSeconds(45));
        when(provisions.credential(WORK)).thenReturn(Optional.of(CREDENTIAL), Optional.of(CREDENTIAL), Optional.of(paused));
    }

    private void verifyDeferral() {
        verify(provisions).defer(WORK, NOW.plusSeconds(45));
        verify(provisions, never()).finish(eq(WORK), any());
        server.verify();
    }

    private void list(int page, String body) {
        server.expect(requestTo(URL + "?page=" + page + "&per_page=100")).andExpect(method(HttpMethod.GET))
                .andExpect(header("Authentication", "bearer cashback-token"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void create(String event, String response) {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authentication", "bearer cashback-token"))
                .andExpect(content().json("""
                        {"event":"%s","url":"%s"}
                        """.formatted(event, CURRENT)))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(response));
    }

    private static String entry(long id, String event, String url) {
        return """
                {"id":%d,"event":"%s","url":"%s"}
                """.formatted(id, event, url);
    }
}
