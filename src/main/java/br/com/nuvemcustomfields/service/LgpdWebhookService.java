package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.restock.RestockPrivacy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

@Service
public class LgpdWebhookService {

    private static final String SUBJECT = "Solicitacao LGPD";

    private final ObjectMapper objectMapper;
    private final SupportService supportService;
    private final StoreErasureRequestService erasureRequests;

    private final RestockPrivacy restock;
    private final FeatureAccessProperties features;

    public LgpdWebhookService(
            ObjectMapper objectMapper,
            SupportService supportService,
            StoreErasureRequestService erasureRequests, RestockPrivacy restock,
            FeatureAccessProperties features
    ) {
        this.objectMapper = objectMapper;
        this.supportService = supportService;
        this.erasureRequests = erasureRequests;
        this.restock=restock;
        this.features=features;
    }

    public void eraseStore(String rawBody) throws Exception {
        JsonNode payload = objectMapper.readTree(rawBody);
        erasureRequests.receive(requiredStoreId(payload), java.time.Instant.now());
    }

    public void forwardToSupport(String requestType, String rawBody) throws Exception {
        JsonNode payload = objectMapper.readTree(rawBody);
        Long storeId = requiredStoreId(payload);
        if (features.allows(storeId, FeatureAccessProperties.Feature.RESTOCK)) {
            restock.customer(payload,requestType.equals("Exclusao dos dados do cliente"));
            supportService.openAutomatedTicket(storeId,SUBJECT,"Pedido recebido: " + requestType
                    + ". A solicitação foi processada no Avise-me.");
            return;
        }
        String message = "Pedido recebido: %s%n%nA solicitacao foi registrada para tratamento manual: localizar os dados do titular nos recursos ativos da loja (incluindo uploads, cashback e producao, quando aplicavel) e responder/excluir conforme a LGPD."
                .formatted(requestType);
        supportService.openAutomatedTicket(storeId, SUBJECT, message);
    }

    private Long requiredStoreId(JsonNode payload) {
        JsonNode storeId = payload.path("store_id");
        if (!storeId.canConvertToLong()) {
            throw new IllegalArgumentException("Payload LGPD sem store_id valido.");
        }
        return storeId.longValue();
    }
}
