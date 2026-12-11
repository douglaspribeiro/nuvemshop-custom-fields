package br.com.nuvemcustomfields.properties;

import br.com.nuvemcustomfields.entity.Store;
import java.util.Arrays;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/** Store-specific feature grants. Configuration errors deny every grant rather than widening access. */
@ConfigurationProperties(prefix = "features")
public record FeatureAccessProperties(String allowed, boolean scheduledPixGlobalBr, boolean livePreviewHomologation) {
    @ConstructorBinding
    public FeatureAccessProperties {}

    public FeatureAccessProperties(String allowed) {
        this(allowed, false, false);
    }

    public FeatureAccessProperties(String allowed, boolean scheduledPixGlobalBr) {
        this(allowed, scheduledPixGlobalBr, false);
    }

    public enum Feature {
        APPS_MENU("apps-menu"),
        RESTOCK("restock"),
        PRODUCT_COMPLEMENTS("product-complements"),
        SCHEDULED_PIX("scheduled-pix"),
        MERCHANT_INTERFACE_PREVIEW("merchant-interface-preview"),
        LIVE_PREVIEW("live-preview");

        private final String key;
        Feature(String key) { this.key = key; }
        public String key() { return key; }
    }

    public boolean allows(Long storeId, Feature feature) {
        if (storeId == null || storeId <= 0 || feature == null) return false;
        if (feature == Feature.LIVE_PREVIEW && !livePreviewHomologation) return false;
        String value = normalized();
        if (value.isEmpty()) return false;
        String[] grants = value.split(",", -1);
        if (Arrays.stream(grants).anyMatch(grant -> !grant.strip().matches("[1-9][0-9]*:[a-z][a-z0-9_-]*"))) return false;
        return Arrays.stream(grants).map(String::strip).anyMatch((storeId + ":" + feature.key())::equals);
    }

    public boolean allowsScheduledPix(Store store) {
        if (store == null) return false;
        return allowsScheduledPix(store.getStoreId(), store.getStoreCountryCode());
    }

    public boolean allowsLivePreview(Long storeId) {
        return livePreviewHomologation && allows(storeId, Feature.LIVE_PREVIEW);
    }

    public boolean allowsScheduledPix(Long storeId, String storeCountryCode) {
        return storeId != null && storeId > 0 && isBrazilCountry(storeCountryCode)
                && (scheduledPixGlobalBr || allows(storeId, Feature.SCHEDULED_PIX));
    }

    public static boolean isBrazilCountry(String countryCode) {
        return countryCode != null && "BR".equalsIgnoreCase(countryCode.strip());
    }

    private String normalized() {
        return allowed == null ? "" : allowed.strip();
    }
}
