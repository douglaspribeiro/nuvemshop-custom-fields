package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.payment.EfiScheduledPixGateway;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class EfiPixCallbackController {
    private final PaymentSubscriptionRepository subscriptions;
    private final PaymentSubscriptionService billing;
    private final EfiScheduledPixGateway pix;
    private final String secret;

    public EfiPixCallbackController(PaymentSubscriptionRepository subscriptions, PaymentSubscriptionService billing,
            EfiScheduledPixGateway pix, @Value("${payments.efi.open-finance.webhook-secret:}") String secret) {
        this.subscriptions=subscriptions; this.billing=billing; this.pix=pix; this.secret=secret;
    }

    @PostMapping("/prod/webhooks/efi-open-finance")
    public ResponseEntity<Void> receive(@RequestParam(defaultValue="") String hmac,@RequestBody JsonNode event) {
        if (secret.isBlank() || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),hmac.getBytes(StandardCharsets.UTF_8)))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        String paymentId = event.path("identificadorPagamento").asText("");
        String requestId = event.path("idProprio").asText("");
        if ("recorrencia".equals(event.path("tipo").asText()) && !paymentId.isBlank()) {
            requestId = pix.requestIdForPayment(paymentId).orElse("");
        }
        if (!requestId.isBlank()) {
            String expectedRequestId = requestId;
            subscriptions.findByProviderSubscriptionId(expectedRequestId)
                    .filter(s -> s.getProvider() == PaymentProviderType.EFI_PIX)
                    .ifPresent(s -> billing.reconcileEfiPix(s.getStoreId(), expectedRequestId));
        }
        return ResponseEntity.noContent().build();
    }
}
