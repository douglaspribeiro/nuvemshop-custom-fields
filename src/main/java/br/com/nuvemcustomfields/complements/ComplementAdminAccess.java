package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.AdminStoreService;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ComplementAdminAccess {
    enum Origin { NC_PILOT, STANDALONE }

    record Context(Store store, Origin origin) {
        boolean canReadCatalog() {
            return ComplementOffers.hasScope(store, "read_products")
                    || ComplementOffers.hasScope(store, "write_products");
        }

        Store catalogStore() {
            if (origin == Origin.STANDALONE && !canReadCatalog()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            return store;
        }
    }

    private final AdminStoreService ncStores;
    private final ComplementInstallations installations;

    ComplementAdminAccess(AdminStoreService ncStores, ComplementInstallations installations) {
        this.ncStores = ncStores;
        this.installations = installations;
    }

    Context require(HttpSession session) {
        if (session.getAttribute(ComplementInstallations.SESSION_KEY) instanceof Long storeId) {
            Store store = installations.store(storeId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
            return new Context(store, Origin.STANDALONE);
        }
        return new Context(ncStores.requireCurrentStore(session), Origin.NC_PILOT);
    }
}
