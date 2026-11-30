package br.com.nuvemcustomfields.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class EfiPixCallbackControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void rejectsEmptySecretOrInvalidHmacWith403AndNeverReconciles() throws Exception {
        var repo = mock(PaymentSubscriptionRepository.class);
        var billing = mock(PaymentSubscriptionService.class);
        var body = mapper.readTree("{\"idProprio\":\"req-1\"}");

        var noSecret = new EfiPixCallbackController(repo, billing, mock(EfiScheduledPixGateway.class), "");
        assertThat(noSecret.receive("anything", body).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        var withSecret = new EfiPixCallbackController(repo, billing, mock(EfiScheduledPixGateway.class), "super-secret-token");
        assertThat(withSecret.receive("", body).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(withSecret.receive("wrong-token", body).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        verify(billing, never()).reconcileEfiPix(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void acceptsValidHmacAndReconcilesOnlyMatchingEfiPixSubscriptions() throws Exception {
        var repo = mock(PaymentSubscriptionRepository.class);
        var billing = mock(PaymentSubscriptionService.class);
        var controller = new EfiPixCallbackController(repo, billing, mock(EfiScheduledPixGateway.class), "super-secret-token");

        var pixSub = new PaymentSubscription();
        pixSub.setStoreId(501L);
        pixSub.setProvider(PaymentProviderType.EFI_PIX);
        when(repo.findByProviderSubscriptionId("req-pix")).thenReturn(Optional.of(pixSub));

        var cardSub = new PaymentSubscription();
        cardSub.setStoreId(502L);
        cardSub.setProvider(PaymentProviderType.EFI);
        when(repo.findByProviderSubscriptionId("req-card")).thenReturn(Optional.of(cardSub));

        var res1 = controller.receive("super-secret-token", mapper.readTree("{\"idProprio\":\"req-pix\"}"));
        assertThat(res1.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(billing).reconcileEfiPix(501L, "req-pix");

        var res2 = controller.receive("super-secret-token", mapper.readTree("{\"idProprio\":\"req-card\"}"));
        assertThat(res2.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(billing, never()).reconcileEfiPix(502L, "req-card");

        var res3 = controller.receive("super-secret-token", mapper.readTree("{}"));
        assertThat(res3.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }
    @Test
    void acceptsDocumentedRecurringWebhookWithoutIdProprio() throws Exception {
        var repo = mock(PaymentSubscriptionRepository.class);
        var billing = mock(PaymentSubscriptionService.class);
        var pix = mock(EfiScheduledPixGateway.class);
        var controller = new EfiPixCallbackController(repo, billing, pix, "test-hmac");
        var subscription = new PaymentSubscription();
        subscription.setStoreId(503L);
        subscription.setProvider(PaymentProviderType.EFI_PIX);
        String paymentId = "urn:efi:ae71713f-875b-4af3-9d85-0bcb43288847";
        when(pix.requestIdForPayment(paymentId)).thenReturn(Optional.of("req-pix"));
        when(repo.findByProviderSubscriptionId("req-pix")).thenReturn(Optional.of(subscription));

        var response = controller.receive("test-hmac", mapper.readTree("""
                {
                  "tipo": "recorrencia",
                  "identificadorPagamento": "urn:efi:ae71713f-875b-4af3-9d85-0bcb43288847",
                  "valor": "19.99", "status": "ativa",
                  "recorrencia": [{"endToEndId": "E123", "status": "agendado", "dataOperacao": "2026-11-30"}]
                }
                """));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(billing).reconcileEfiPix(503L, "req-pix");
    }

}
