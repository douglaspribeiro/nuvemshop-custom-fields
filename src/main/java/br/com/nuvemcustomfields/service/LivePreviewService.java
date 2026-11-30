package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LivePreviewService {
    private final FeatureAccessProperties features;
    private final PersonalizationRuleRepository rules;
    private final NuvemshopApiClient api;

    public LivePreviewService(FeatureAccessProperties features, PersonalizationRuleRepository rules, NuvemshopApiClient api) {
        this.features = features;
        this.rules = rules;
        this.api = api;
    }

    public boolean available(Store store) {
        return store.isActive() && features.allows(store.getStoreId(), FeatureAccessProperties.Feature.LIVE_PREVIEW);
    }

    @Transactional(readOnly = true)
    public PersonalizationRule requireRule(Store store, Long productId) {
        if (!available(store)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rules.findWithFieldsByStoreIdAndProductId(store.getStoreId(), productId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record CatalogImage(long id, String url, int position) {}

    public List<CatalogImage> images(Store store, Long productId) {
        if (!available(store)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var images = new ArrayList<CatalogImage>();
        for (var node : api.getCatalogProduct(store, productId).path("images")) {
            long id = node.path("id").asLong();
            String url = node.path("src").asText("").strip();
            if (url.startsWith("http://")) url = "https://" + url.substring("http://".length());
            if (id > 0 && LivePreview.validImageUrl(url)) {
                images.add(new CatalogImage(id, url, node.path("position").asInt(images.size() + 1)));
            }
        }
        return images.stream().sorted(Comparator.comparingInt(CatalogImage::position)).toList();
    }

    @Transactional
    public void save(Store store, Long productId, LivePreview preview) {
        var rule = requireRule(store, productId);
        if (preview != null && (!preview.valid() || rule.getFields().stream().noneMatch(
                field -> preview.fieldId().equals(field.getId()) && LivePreview.acceptsField(field)))) {
            throw new IllegalArgumentException("live.preview.invalid");
        }
        rule.setLivePreview(preview);
    }
}
