package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.StoreSalesSync;
import br.com.nuvemcustomfields.entity.StoreSalesSync.AccessIssue;
import br.com.nuvemcustomfields.repository.StoreSalesSyncRepository;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class StoreConnectionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(StoreConnectionService.class);

    private final StoreSalesSyncRepository syncs;
    private final NuvemshopApiClient api;

    public StoreConnectionService(StoreSalesSyncRepository syncs, NuvemshopApiClient api) {
        this.syncs = syncs;
        this.api = api;
    }

    public String verifyKnownFailure(Store store) {
        return accessFailure(store).map(sync -> verify(store, sync)).orElse(null);
    }

    public String verify(Store store) {
        return verify(store, accessFailure(store).orElse(null));
    }

    private Optional<StoreSalesSync> accessFailure(Store store) {
        return syncs.findById(store.getStoreId()).filter(state -> state.accessIssue() != null);
    }

    private String verify(Store store, StoreSalesSync sync) {
        String token = store.getAccessToken();
        if (token == null || token.isBlank()) return AccessIssue.AUTH_REQUIRED.name();
        try {
            if (sync == null) {
                api.getStoreProfile(store);
            } else {
                var orders = api.listOrdersForSales(store, 1, 1, null, null, null, null);
                if (orders == null || !orders.isArray()) return "UNAVAILABLE";
            }
        } catch (RestClientResponseException ex) {
            AccessIssue issue = AccessIssue.fromStatus(ex.getStatusCode().value());
            if (issue != null) return issue.name();
            LOGGER.warn("admin.connection.check_failed store_id={} status={}", store.getStoreId(), ex.getStatusCode().value());
            return "UNAVAILABLE";
        } catch (RestClientException ex) {
            LOGGER.warn("admin.connection.check_failed store_id={} error={}", store.getStoreId(), ex.getClass().getSimpleName());
            return "UNAVAILABLE";
        }
        if (sync != null) {
            syncs.queueRetry(store.getStoreId(), sync.getLastError(), sync.getLastAttemptAt(), token, StoreSalesSync.RETRY_PENDING);
        }
        return null;
    }
}
