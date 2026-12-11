package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.HashSet;

@Service
public class VariantPersonalizationService {
    private final NuvemshopApiClient api;
    private final PersonalizationRuleRepository rules;
    private final StorefrontCache cache;
    private final OptionImageService images;

    public VariantPersonalizationService(NuvemshopApiClient api, PersonalizationRuleRepository rules, StorefrontCache cache,
            OptionImageService images) {
        this.api = api;
        this.rules = rules;
        this.cache = cache;
        this.images = images;
    }

    @Transactional
    public void save(Store store, Long product, boolean restricted, List<Long> selected) {
        save(store, product, restricted, selected, false, null);
    }

    @Transactional
    public void save(Store store, Long product, boolean restricted, List<Long> selected, boolean independent,
                     Long editorVariantId) {
        images.lockStore(store.getStoreId());
        var rule = rules.findByStoreIdAndProductId(store.getStoreId(), product)
                .orElseThrow(() -> new IllegalArgumentException("variant.product.invalid"));
        var ids = selected == null ? List.<Long>of() : selected.stream().distinct().toList();
        // Fetch through the authenticated store endpoint, even when disabling the condition.
        var variants = api.listProductVariants(store, product);
        var available = new HashSet<>(variants.stream().map(NuvemshopApiClient.ProductVariant::id).toList());
        boolean hasCombinations = variants.size() > 1 || variants.stream().anyMatch(variant -> !variant.name().isBlank());
        boolean selectionValid = independent
                ? hasCombinations && (editorVariantId == null || available.contains(editorVariantId))
                : !ids.isEmpty() && available.containsAll(ids);
        if (restricted && !selectionValid) {
            throw new IllegalArgumentException("variant.selection.invalid");
        }
        rule.setVariantRestricted(restricted);
        rule.setVariantIds(restricted && !independent ? ids : List.of());
        rules.save(rule);
        cache.invalidateStoreAfterCommit(store.getStoreId());
    }
}
