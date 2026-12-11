package br.com.nuvemcustomfields.payment;

import br.com.nuvemcustomfields.testsupport.TestRestClients;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.MercadoPagoProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MercadoPagoGatewayTest {
    private static final String SECRET = "webhook-secret";

    @Test
    void createsCreditCardSubscriptionPlanWithoutPayerEmail() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.example.com/preapproval_plan"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer access-token"))
                .andExpect(header("X-Idempotency-Key", "ncf_123_ref"))
                .andExpect(jsonPath("$.external_reference").doesNotExist())
                .andExpect(jsonPath("$.payer_email").doesNotExist())
                .andExpect(jsonPath("$.auto_recurring.currency_id").value("BRL"))
                .andExpect(jsonPath("$.payment_methods_allowed.payment_types[0].id").value("credit_card"))
                .andRespond(withSuccess("{\"id\":\"plan-1\",\"init_point\":\"https://mp.test/checkout\",\"status\":\"active\"}",
                        MediaType.APPLICATION_JSON));

        Store store = new Store();
        store.setStoreId(123L);
        store.setStoreCountryCode("BR");
        store.setStoreCurrency("BRL");
        MercadoPagoGateway gateway = gateway(builder);

        GatewayCheckout checkout = gateway.createCheckout(store, PlanType.PREMIUM, "ncf_123_ref",
                "https://app.test/return");

        assertThat(checkout.subscriptionId()).isNull();
        assertThat(checkout.checkoutResourceId()).isEqualTo("plan-1");
        assertThat(checkout.checkoutUrl()).isEqualTo("https://mp.test/checkout");
        server.verify();
    }

    @Test
    void readsPlanIdFromCreatedSubscription() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.example.com/preapproval/sub-1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"id":"sub-1","preapproval_plan_id":"plan-1","status":"authorized",
                         "auto_recurring":{"currency_id":"BRL","transaction_amount":19.99}}
                        """, MediaType.APPLICATION_JSON));

        GatewaySubscription subscription = gateway(builder).getSubscription("sub-1");

        assertThat(subscription.checkoutResourceId()).isEqualTo("plan-1");
        assertThat(subscription.amount()).isEqualByComparingTo("19.99");
        server.verify();
    }

    @Test
    void cancelsUnusedCheckoutPlan() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.example.com/preapproval_plan/plan-1"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.status").value("cancelled"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        gateway(builder).cancelCheckout("plan-1");

        server.verify();
    }

    @Test
    void cancelsLegacyPendingSubscriptionWithMercadoPagoStatusSpelling() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.example.com/preapproval/sub-1"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.status").value("cancelled"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        gateway(builder).cancel("sub-1");

        server.verify();
    }

    @Test
    void validatesOfficialWebhookManifestAndRejectsTampering() throws Exception {
        MercadoPagoGateway gateway = gateway(TestRestClients.jackson2Builder());
        String dataId = "SUB-123";
        String requestId = "req-456";
        String timestamp = "1758660000";
        String manifest = "id:sub-123;request-id:req-456;ts:1758660000;";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String digest = HexFormat.of().formatHex(mac.doFinal(manifest.getBytes(StandardCharsets.UTF_8)));
        String body = "{\"id\":99,\"type\":\"subscription_preapproval\",\"action\":\"updated\",\"data\":{\"id\":\"SUB-123\"}}";

        GatewayNotification notification = gateway.verifyNotification(body, "ts=" + timestamp + ",v1=" + digest, requestId, dataId);

        assertThat(notification.resourceId()).isEqualTo(dataId);
        assertThat(notification.type()).isEqualTo("subscription_preapproval");
        assertThatThrownBy(() -> gateway.verifyNotification(body, "ts=" + timestamp + ",v1=bad", requestId, dataId))
                .isInstanceOf(PaymentGatewayException.class);
    }

    @Test
    void capturesPhoneFromAuthenticatedPaymentWithoutChangingInvoiceStatus() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.example.com/authorized_payments/invoice-1"))
                .andRespond(withSuccess("""
                    {"id":"invoice-1","preapproval_id":"sub-1","payment":{"id":12345,"status":"approved"}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.example.com/v1/payments/12345"))
                .andExpect(header("Authorization", "Bearer access-token"))
                .andRespond(withSuccess("""
                    {"id":12345,"payer":{"phone":{"area_code":"11","number":"999999999"}}}
                    """, MediaType.APPLICATION_JSON));
        var invoice = gateway(builder).getInvoice("invoice-1");
        assertThat(invoice.payerPhone()).isEqualTo("11999999999");
        assertThat(invoice.approved()).isTrue();
        server.verify();
    }

    @Test
    void contactLookupFailureDoesNotBlockApprovedPayment() {
        RestClient.Builder builder = TestRestClients.jackson2Builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.example.com/authorized_payments/invoice-1"))
                .andRespond(withSuccess("""
                    {"id":"invoice-1","preapproval_id":"sub-1","payment":{"id":12345,"status":"approved"}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.example.com/v1/payments/12345"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());
        var invoice = gateway(builder).getInvoice("invoice-1");
        assertThat(invoice.payerPhone()).isNull();
        assertThat(invoice.approved()).isTrue();
        server.verify();
    }

    private MercadoPagoGateway gateway(RestClient.Builder builder) {
        return new MercadoPagoGateway(new MercadoPagoProperties(true, "https://api.example.com", "access-token",
                SECRET, 3, new BigDecimal("19.99"), new BigDecimal("29.99")), builder, new ObjectMapper());
    }
}
