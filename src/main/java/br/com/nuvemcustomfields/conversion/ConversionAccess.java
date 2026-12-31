package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Fail-closed gate for the Vitrine de Conversão. A real store needs the global flag AND a
 * per-store allowlist grant; the fictional BR/AR stores only work under the local
 * homologation profile with its property on, never in prod/production.
 */
@Service
class ConversionAccess {
    private final ConversionProperties properties;
    private final FeatureAccessProperties features;
    private final Environment environment;

    ConversionAccess(ConversionProperties properties, FeatureAccessProperties features, Environment environment) {
        this.properties = properties;
        this.features = features;
        this.environment = environment;
    }

    ConversionProperties properties() {
        return properties;
    }

    boolean realStoreEnabled(long storeId) {
        return properties.enabled()
                && features.allows(storeId, FeatureAccessProperties.Feature.CONVERSION_SHOWCASE);
    }

    boolean fixtureEnabled(long storeId) {
        return ConversionFixture.isFixture(storeId)
                && environment.acceptsProfiles(Profiles.of("local-homolog & !prod & !production"))
                && Boolean.TRUE.equals(environment.getProperty("local.homologation.enabled", Boolean.class));
    }

    boolean enabled(long storeId) {
        return realStoreEnabled(storeId) || fixtureEnabled(storeId);
    }

    void requireEnabled(long storeId) {
        if (!enabled(storeId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    /**
     * PREVIEW (no subscription) is only free inside the closed pilot: the local fixture, or a
     * real allowlisted store while {@code conversion.pilot.free-preview-enabled} is explicitly
     * on. Outside that, publishing/serving requires an active paid period.
     */
    boolean freePreviewAllowed(long storeId) {
        return fixtureEnabled(storeId)
                || (realStoreEnabled(storeId) && properties.pilot().freePreviewEnabled());
    }

    boolean oauthConfigured() {
        return properties.enabled() && properties.oauth().configured();
    }
}
