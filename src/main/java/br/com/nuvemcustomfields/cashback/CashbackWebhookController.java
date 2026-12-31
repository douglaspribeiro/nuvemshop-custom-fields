package br.com.nuvemcustomfields.cashback;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Collections;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.webhooks.enabled"}, havingValue = "true")
class CashbackWebhookController {
    private static final int MAX_BODY = 4096;
    private static final String SIGNATURE = "x-linkedstore-hmac-sha256";

    private final CashbackOAuth oauth;
    private final CashbackOrderQueue queue;
    private final CashbackEntitlements entitlements;
    private final ObjectMapper json;

    CashbackWebhookController(CashbackOAuth oauth, CashbackOrderQueue queue,
                              CashbackEntitlements entitlements, ObjectMapper json) {
        this.oauth = oauth;
        this.queue = queue;
        this.entitlements = entitlements;
        this.json = json;
    }

    @PostMapping(CashbackOAuth.ORDER_WEBHOOK_PATH + "{route}")
    ResponseEntity<Void> receive(@PathVariable UUID route, HttpServletRequest request) throws IOException {
        if (!oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())) {
            return ResponseEntity.notFound().build();
        }
        var signatures = Collections.list(request.getHeaders(SIGNATURE));
        if (signatures.size() != 1 || !signatures.getFirst().matches("[a-f0-9]{64}")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        if (request.getContentLengthLong() > MAX_BODY) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        if (!oauth.verifiesWebhook(body, signatures.getFirst())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        long store;
        long order;
        String event;
        try {
            var payload = json.readTree(body);
            if (payload == null || !payload.isObject()) {
                return ResponseEntity.badRequest().build();
            }
            event = payload.path("event").asText("");
            store = NuvemshopCashbackOrders.legacyId(payload.path("store_id").asText(""));
            order = NuvemshopCashbackOrders.legacyId(payload.path("id").asText(""));
        } catch (IOException | IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
        if ("app/uninstalled".equals(event)) {
            // Neste evento o id é o do app, não o de um pedido.
            if (!oauth.clientId().equals(Long.toString(order))) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            try {
                return entitlements.revokeOnUninstall(oauth.clientId(), store, route)
                        ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
            } catch (DataAccessException | TransactionException ex) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
        }
        if (!CashbackWebhookProvisioner.ORDER_EVENTS.contains(event)) {
            return ResponseEntity.badRequest().build();
        }
        try {
            var orderRef = NuvemshopCashbackOrders.reference(oauth.clientId(), store, order);
            return queue.accept(route, new CashbackPlatform.Signal(orderRef, event))
                    ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
        } catch (DataAccessException | TransactionException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

}
