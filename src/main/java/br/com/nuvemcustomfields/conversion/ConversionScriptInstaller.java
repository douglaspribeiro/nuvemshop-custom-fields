package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import java.net.URI;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Associates the Vitrine SDK script ({@code vitrine-conversao-sdk.js}, registered in the
 * Partner Portal) with a store. Inert until {@code conversion.script-id} is configured and
 * the app origin is public HTTPS; association is idempotent and failures never block the panel.
 */
@Service
class ConversionScriptInstaller {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConversionScriptInstaller.class);

    private final ConversionAccess access;
    private final NuvemshopApiClient api;
    private final NuvemshopProperties nuvemshop;
    private final Set<Long> associated = ConcurrentHashMap.newKeySet();

    ConversionScriptInstaller(ConversionAccess access, NuvemshopApiClient api, NuvemshopProperties nuvemshop) {
        this.access = access;
        this.api = api;
        this.nuvemshop = nuvemshop;
    }

    boolean configured() {
        return access.properties().scriptIdValue() != null && publicHttps(nuvemshop.appBaseUrl());
    }

    /** Returns true when the script is (now) associated, false when skipped or failed. */
    boolean associate(Store credentialStore) {
        Long scriptId = access.properties().scriptIdValue();
        if (scriptId == null || credentialStore == null || !publicHttps(nuvemshop.appBaseUrl())) {
            return false;
        }
        long storeId = credentialStore.getStoreId();
        if (associated.contains(storeId)) return true;
        try {
            var scripts = api.listScripts(credentialStore);
            var rows = scripts != null && scripts.path("result").isArray() ? scripts.path("result") : scripts;
            boolean present = rows != null && rows.isArray() && java.util.stream.StreamSupport
                    .stream(rows.spliterator(), false)
                    .anyMatch(script -> script.path("id").asLong(-1) == scriptId);
            if (!present) api.createScript(credentialStore, scriptId);
            associated.add(storeId);
            LOGGER.info("conversion.script.associated store_id={} script_id={} created={}",
                    storeId, scriptId, !present);
            return true;
        } catch (RuntimeException failure) {
            LOGGER.warn("conversion.script.associate_failed store_id={} script_id={} message={}",
                    storeId, scriptId, failure.getMessage());
            return false;
        }
    }

    /** Best effort on uninstall; the token may already be dead. */
    void dissociate(Store credentialStore) {
        Long scriptId = access.properties().scriptIdValue();
        if (scriptId == null || credentialStore == null) return;
        associated.remove(credentialStore.getStoreId());
        try {
            api.deleteScript(credentialStore, scriptId);
        } catch (RuntimeException failure) {
            LOGGER.warn("conversion.script.dissociate_failed store_id={} script_id={} message={}",
                    credentialStore.getStoreId(), scriptId, failure.getMessage());
        }
    }

    static boolean publicHttps(String value) {
        try {
            var uri = URI.create(value);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && host != null
                    && !"localhost".equalsIgnoreCase(host) && !"127.0.0.1".equals(host);
        } catch (RuntimeException invalid) {
            return false;
        }
    }
}
