package br.com.nuvemcustomfields.conversion;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Vitrine de Conversão runtime switches. Everything defaults to off/empty: a store only
 * reaches the module when {@code enabled} is true AND the store is allowlisted in
 * {@code features.allowed} ({@code <storeId>:conversion-showcase}). OAuth (separate Partner
 * app), script association and billing stay inert until their credentials/ids are configured.
 */
@ConfigurationProperties(prefix = "conversion")
record ConversionProperties(
        boolean enabled,
        OAuth oauth,
        String scriptId,
        Billing billing,
        Pilot pilot,
        Telemetry telemetry,
        Catalog catalog) {

    ConversionProperties {
        oauth = oauth == null ? new OAuth(null, null, null) : oauth;
        billing = billing == null ? new Billing(false, null) : billing;
        pilot = pilot == null ? new Pilot(false, null) : pilot;
        telemetry = telemetry == null ? new Telemetry(0, 0, 0) : telemetry;
        catalog = catalog == null ? new Catalog(0) : catalog;
    }

    static ConversionProperties disabled() {
        return new ConversionProperties(false, null, null, null, null, null, null);
    }

    /** Separate Partner app credentials; blank means "same app as Campos Personalizados". */
    record OAuth(String clientId, String clientSecret, String expectedScopes) {
        boolean configured() {
            return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank();
        }
    }

    /** No provider is wired yet; enabling this alone never charges or grants access. */
    record Billing(boolean enabled, String provider) {
        boolean configured() {
            return enabled && provider != null && !provider.isBlank();
        }
    }

    record Pilot(boolean freePreviewEnabled, BigDecimal monthlyReferenceBrl) {
        BigDecimal monthlyReference() {
            return monthlyReferenceBrl == null ? new BigDecimal("59") : monthlyReferenceBrl;
        }
    }

    record Telemetry(int maxEventsPerMinutePerIp, int maxEventsPerMinutePerStore, int retentionDays) {
        int perIpLimit() { return maxEventsPerMinutePerIp > 0 ? maxEventsPerMinutePerIp : 60; }
        int perStoreLimit() { return maxEventsPerMinutePerStore > 0 ? maxEventsPerMinutePerStore : 600; }
        int retention() { return retentionDays; }
    }

    record Catalog(int pageSize) {
        int size() { return pageSize > 0 ? Math.min(pageSize, 200) : 50; }
    }

    Long scriptIdValue() {
        if (scriptId == null || scriptId.isBlank()) return null;
        try {
            long value = Long.parseLong(scriptId.strip());
            return value > 0 ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
