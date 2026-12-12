package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LivePreviewAccess {

    private final FeatureAccessProperties features;
    private final boolean homologationEnabled;

    public LivePreviewAccess(FeatureAccessProperties features,
                             @Value("${features.live-preview-homologation:false}") boolean homologationEnabled) {
        this.features = features;
        this.homologationEnabled = homologationEnabled;
    }

    public boolean allows(Long storeId) {
        return homologationEnabled && features.allows(storeId, FeatureAccessProperties.Feature.LIVE_PREVIEW);
    }
}
