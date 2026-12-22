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
    private final ObjectMapper json;

    CashbackWebhookController(CashbackOAuth oauth, CashbackOrderQueue queue, ObjectMapper json) {
        this.oauth = oauth;
        this.queue = queue;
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
            store = positiveId(payload.path("store_id"));
            order = positiveId(payload.path("id"));
        } catch (IOException | IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
        if (!CashbackWebhookProvisioner.ORDER_EVENTS.contains(event)) {
            return ResponseEntity.badRequest().build();
        }
        try {
            return queue.accept(route, store, order, event)
                    ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
        } catch (DataAccessException | TransactionException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    private static long positiveId(JsonNode field) {
        String id = field.asText("");
        if (!id.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Identificador inválido");
        }
        return Long.parseLong(id);
    }
}
