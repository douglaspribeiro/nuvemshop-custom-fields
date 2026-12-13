package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LivePreviewService {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    private final LivePreviewAccess access;
    private final PersonalizationRuleRepository rules;
    private final NuvemshopApiClient api;

    public LivePreviewService(LivePreviewAccess access, PersonalizationRuleRepository rules, NuvemshopApiClient api) {
        this.access = access;
        this.rules = rules;
        this.api = api;
    }

    public boolean available(Store store) {
        return store.isActive() && access.allows(store.getStoreId());
    }

    @Transactional(readOnly = true)
    public PersonalizationRule requireRule(Store store, Long productId) {
        if (!available(store)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rules.findWithFieldsByStoreIdAndProductId(store.getStoreId(), productId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record CatalogImage(long id, String url, int position) {}

    public record Catalog(List<CatalogImage> images, List<NuvemshopApiClient.ProductVariant> variants) {}

    public Catalog catalog(Store store, Long productId) {
        if (!available(store)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var product = api.getCatalogProduct(store, productId);
        var images = new ArrayList<CatalogImage>();
        for (var node : product.path("images")) {
            long id = node.path("id").asLong();
            String url = node.path("src").asText("").strip();
            if (url.startsWith("http://")) url = "https://" + url.substring("http://".length());
            if (id > 0 && LivePreview.validImageUrl(url)) {
                images.add(new CatalogImage(id, url, node.path("position").asInt(images.size() + 1)));
            }
        }
        return new Catalog(images.stream().sorted(Comparator.comparingInt(CatalogImage::position)).toList(),
                NuvemshopApiClient.productVariants(store, productId, product));
    }

    public List<NuvemshopApiClient.ProductVariant> eligibleVariants(PersonalizationRule rule, Catalog catalog) {
        if (!rule.isVariantRestricted()) return catalog.variants();
        var eligible = java.util.Set.copyOf(rule.getVariantIds());
        return catalog.variants().stream().filter(variant -> eligible.contains(variant.id())).toList();
    }

    public static boolean acceptsOptionField(PersonalizationField field) {
        if (field.getFieldType() != FieldType.IMAGE_SELECT) return false;
        try {
            return !field.imageOptions().isEmpty();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean acceptsPhotoField(PersonalizationField field) {
        return field.getFieldType() == FieldType.FILE_UPLOAD && acceptsPhotoFormats(field.getOptionsText());
    }

    public static boolean acceptsPhotoFormats(String formats) {
        try {
            var accepted = BuyerUploadService.formats(formats);
            return accepted.contains("JPEG") || accepted.contains("PNG");
        } catch (BuyerUploadLedger.Rejected invalid) {
            return false;
        }
    }

    public String editorComposition(PersonalizationRule rule) {
        if (rule.getLivePreviewFacesJson() != null) return rule.getLivePreviewFacesJson();
        return rule.getLivePreview() == null ? "{\"faces\":[]}"
                : LivePreviewComposition.ofLegacy(rule.getLivePreview(), "").toJson();
    }

    @Transactional
    public void saveComposition(Store store, Long productId, LivePreviewComposition draft, Catalog catalog) {
        var rule = requireRule(store, productId);
        var urls = new HashMap<Long, String>();
        catalog.images().forEach(image -> urls.putIfAbsent(image.id(), image.url()));
        var fieldIds = rule.getFields().stream().filter(LivePreview::acceptsField)
                .map(PersonalizationField::getId).collect(Collectors.toSet());
        var variantIds = eligibleVariants(rule, catalog).stream().map(NuvemshopApiClient.ProductVariant::id)
                .collect(Collectors.toSet());
        var photoIds = OrderProductionService.allowed(store) && releaseFlags.enabled(GlobalReleaseFlags.Flag.ULTRA_PRODUCTION)
                ? rule.getFields().stream().filter(LivePreviewService::acceptsPhotoField)
                        .map(PersonalizationField::getId).collect(Collectors.toSet())
                : java.util.Set.<Long>of();
        var optionIds = OrderProductionService.allowed(store) && releaseFlags.enabled(GlobalReleaseFlags.Flag.ULTRA_PRODUCTION)
                ? rule.getFields().stream().filter(LivePreviewService::acceptsOptionField)
                        .map(PersonalizationField::getId).collect(Collectors.toSet())
                : java.util.Set.<Long>of();
        var canonical = draft.validated(fieldIds, photoIds, optionIds, urls::get, variantIds);
        String json = canonical.toJson();
        LivePreviewComposition.requireFitsStorage(json);
        rule.setLivePreviewFacesJson(json);
        rule.setLivePreview(canonical.faces().getFirst().legacy());
    }

    @Transactional
    public void save(Store store, Long productId, LivePreview preview) {
        var rule = requireRule(store, productId);
        if (preview != null && (!preview.valid() || rule.getFields().stream().noneMatch(
                field -> preview.fieldId().equals(field.getId()) && LivePreview.acceptsField(field)))) {
            throw new IllegalArgumentException("live.preview.invalid");
        }
        if (preview != null && rule.getLivePreviewFacesJson() != null)
            throw new IllegalArgumentException("live.preview.composition.invalid");
        rule.setLivePreview(preview);
        if (preview == null) rule.setLivePreviewFacesJson(null);
    }
}
