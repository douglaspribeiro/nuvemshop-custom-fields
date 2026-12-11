package br.com.nuvemcustomfields.properties;

import java.util.Arrays;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/** Store-specific feature grants. Configuration errors deny every grant rather than widening access. */
@ConfigurationProperties(prefix = "features")
public record FeatureAccessProperties(String allowed, boolean livePreviewHomologation) {
    @ConstructorBinding
    public FeatureAccessProperties {}

    public FeatureAccessProperties(String allowed) {
        this(allowed, false);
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

    private String normalized() {
        return allowed == null ? "" : allowed.strip();
    }
}
