package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.dto.FieldForm;
import br.com.nuvemcustomfields.dto.NicheTemplate;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class PersonalizationAdminService {
    @org.springframework.beans.factory.annotation.Autowired
    private BuyerUploadLedger buyerUploads;

    @org.springframework.beans.factory.annotation.Autowired
    private StorefrontCache storefrontCache;

    @org.springframework.beans.factory.annotation.Autowired
    private OrderPersonalizationCatalog personalizationCatalog;

    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    public boolean fieldConditionsAvailable(Long storeId) {
        return storeId != null && storeId > 0 && releaseFlags.enabled(GlobalReleaseFlags.Flag.FIELD_CONDITIONS);
    }

    private void applyCondition(Long storeId, PersonalizationField field, FieldForm form) {
        Long source = form.getConditionSourceId();
        String option = form.getConditionOption();
        if (!form.isConditionEdited() && source == null && option == null) return;
        if (!fieldConditionsAvailable(storeId)) throw new IllegalArgumentException("field.conditions.unavailable");
        field.setConditionSourceId(source);
        field.setConditionOption(source == null && "".equals(option) ? null : option);
    }

    private void invalidateFields(Long storeId) {
        if (storefrontCache != null) storefrontCache.invalidateStoreAfterCommit(storeId);
    }

    private void remember(PersonalizationField field) {
        if (personalizationCatalog != null) personalizationCatalog.remember(field);
    }

    private final OptionImageService images;
    private final PlanLimitService limits;
    private final StoreRepository stores;
    private final PersonalizationRuleRepository ruleRepository;
    private final PersonalizationFieldRepository fieldRepository;

    public PersonalizationAdminService(
            PersonalizationRuleRepository ruleRepository,
            PersonalizationFieldRepository fieldRepository,
            OptionImageService images, PlanLimitService limits, StoreRepository stores
    ) {
        this.images = images;
        this.limits = limits; this.stores = stores;
        this.ruleRepository = ruleRepository;
        this.fieldRepository = fieldRepository;
    }

    public boolean imagesEnabled() { return images.enabled(); }

    public List<PersonalizationRule> listRules(Long storeId) {
        return ruleRepository.findByStoreIdOrderByProductNameAsc(storeId);
    }

    public long countFields(Long storeId) {
        return fieldRepository.countByStoreId(storeId);
    }

    public List<Long> configuredFieldProductIds(Long storeId) {
        return fieldRepository.findConfiguredProductIdsByStoreId(storeId);
    }

    public boolean hasRule(Long storeId, Long productId) {
        return ruleRepository.findByStoreIdAndProductId(storeId, productId).isPresent();
    }

    @Transactional
    public PersonalizationRule ensureRule(Long storeId, Long productId, String productName) {
        PersonalizationRule rule = ruleRepository.findByStoreIdAndProductId(storeId, productId)
                .orElseGet(PersonalizationRule::new);
        rule.setStoreId(storeId);
        rule.setProductId(productId);
        if (productName != null && !productName.isBlank()) {
            rule.setProductName(productName.strip());
        }
        return ruleRepository.save(rule);
    }

    @Transactional(readOnly = true)
    public PersonalizationRule requireRuleWithFields(Long storeId, Long productId) {
        return findRuleWithFields(storeId, productId)
                .orElseThrow(() -> new IllegalArgumentException("Regra de personalizacao nao encontrada."));
    }

    @Transactional(readOnly = true)
    public Optional<PersonalizationRule> findRuleWithFields(Long storeId, Long productId) {
        return ruleRepository.findWithFieldsByStoreIdAndProductId(storeId, productId).map(rule -> {
            rule.getFields().sort(Comparator.comparing(PersonalizationField::getSortOrder).thenComparing(PersonalizationField::getId));
            return rule;
        });
    }

    @Transactional
    public void addField(Long storeId, Long productId, FieldForm form) {
        addField(storeId, productId, form, null);
    }

    @Transactional
    public void addField(Long storeId, Long productId, FieldForm form, Long duplicateFieldId) {
        addField(storeId, productId, form, duplicateFieldId, null);
    }

    @Transactional
    public void addField(Long storeId, Long productId, FieldForm form, Long duplicateFieldId, Long variantId) {
        images.lockStore(storeId);
        PersonalizationRule rule = ruleRepository.findByStoreIdAndProductId(storeId, productId)
                .orElseThrow(() -> new IllegalArgumentException("Regra de personalizacao nao encontrada."));
        if (rule.usesIndependentVariants() != (variantId != null)) {
            throw new IllegalArgumentException("variant.selection.invalid");
        }
        var scoped = rule.fieldsForVariant(variantId);
        if (duplicateFieldId != null || variantId != null) {
            var store = stores.findActiveByStoreId(storeId)
                    .orElseThrow(() -> new IllegalArgumentException("editor.duplicate.unavailable"));
            long limit = limits.fieldLimit(store.getEffectivePlan());
            if (limit >= 0 && scoped.size() >= limit) throw new IllegalArgumentException("flash.field.limit");
            if (duplicateFieldId != null && scoped.stream().noneMatch(field -> field.getId().equals(duplicateFieldId))) {
                throw new IllegalArgumentException("editor.duplicate.unavailable");
            }
        }
        PersonalizationField field = new PersonalizationField();
        validateImagePlan(storeId, productId, form, field);
        applyForm(field, form);
        applyCondition(storeId, field, form);
        field.setVariantId(variantId);
        var finalFields = new ArrayList<>(rule.getFields());
        finalFields.add(field);
        FieldVisibilityConditions.validate(finalFields);
        field.setRule(rule);
        fieldRepository.saveAndFlush(field);
        rule.getFields().add(field);
        remember(field);
        images.bind(field, field.imageOptions(), duplicateFieldId);
        invalidateFields(storeId);
    }

    @Transactional
    public void updateField(Long storeId, Long productId, Long fieldId, FieldForm form) {
        images.lockStore(storeId);
        PersonalizationRule rule = requireRuleWithFields(storeId, productId);
        PersonalizationField field = rule.getFields().stream()
                .filter(candidate -> candidate.getId().equals(fieldId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Campo nao encontrado para esta loja/produto."));
        validateImagePlan(storeId, productId, form, field);
        remember(field);
        applyForm(field, form);
        applyCondition(storeId, field, form);
        FieldVisibilityConditions.validate(rule.getFields());
        fieldRepository.saveAndFlush(field);
        remember(field);
        images.bind(field, field.imageOptions());
        invalidateFields(storeId);
    }

    @Transactional
    public void deleteField(Long storeId, Long productId, Long fieldId) {
        images.lockStore(storeId);
        var finalFields = new ArrayList<>(requireRuleWithFields(storeId, productId).getFields());
        var field = finalFields.stream().filter(candidate -> candidate.getId().equals(fieldId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Campo nao encontrado para esta loja/produto."));
        finalFields.remove(field);
        FieldVisibilityConditions.validate(finalFields);
        remember(field);
        images.deleteField(storeId, productId, fieldId);
        int deleted = fieldRepository.deleteByIdAndStoreIdAndProductId(fieldId, storeId, productId);
        if (storefrontCache != null) storefrontCache.invalidateStoreAfterCommit(storeId);
        if (deleted == 0) {
            throw new IllegalArgumentException("Campo nao encontrado para esta loja/produto.");
        }
    }

    @Transactional
    public void deleteRule(Long storeId, Long productId) {
        images.lockStore(storeId);
        ruleRepository.findWithFieldsByStoreIdAndProductId(storeId,productId)
                .ifPresent(rule -> rule.getFields().forEach(this::remember));
        images.deleteProduct(storeId, productId);
        ruleRepository.deleteByStoreIdAndProductId(storeId, productId);
    }

    @Transactional
    public int applyTemplate(Store store, Long productId, String productName, NicheTemplate template, PlanLimitService planLimitService) {
        images.lockStore(store.getStoreId());
        store=stores.findActiveByStoreId(store.getStoreId()).orElseThrow(()->new StoreTemplateService.Invalid("template.not.found"));
        if(!hasRule(store.getStoreId(),productId) && !planLimitService.canAddProduct(store))
            throw new StoreTemplateService.Invalid("template.products.limit");
        ruleRepository.findWithFieldsByStoreIdAndProductId(store.getStoreId(), productId)
                .ifPresent(existing -> FieldVisibilityConditions.requireTemplateCompatible(existing.getFields()));
        PersonalizationRule rule = ensureRule(store.getStoreId(), productId, productName);
        long limit=planLimitService.fieldLimit(store.getEffectivePlan());
        if(limit!=-1 && fieldRepository.countByRuleId(rule.getId())+template.fields().size()>limit)
            throw new StoreTemplateService.Invalid("template.fields.limit");
        var names=new java.util.HashSet<String>();
        for(var field:fieldRepository.findByRuleIdOrderBySortOrderAscIdAsc(rule.getId()))names.add(OrderPersonalization.propertyName(field.getLabel()).toLowerCase(java.util.Locale.ROOT));
        for(var definition:template.fields())if(!names.add(OrderPersonalization.propertyName(definition.label()).toLowerCase(java.util.Locale.ROOT)))
            throw new StoreTemplateService.Invalid("template.labels.duplicate");
        int created = 0;
        int sortOrder = fieldRepository.findByRuleIdOrderBySortOrderAscIdAsc(rule.getId()).stream().mapToInt(PersonalizationField::getSortOrder).max().orElse(-1)+1;
        for (var fieldTemplate : template.fields()) {
            PersonalizationField field = new PersonalizationField();
            var form = fieldTemplate.toForm(sortOrder++);
            validateImagePlan(store.getStoreId(), productId, form, field);
            applyForm(field, form);
            field.setRule(rule);
            fieldRepository.saveAndFlush(field);
            remember(field);
            images.bind(field, field.imageOptions());
            created++;
        }
        return created;
    }

    private void validateImagePlan(Long storeId, Long productId, FieldForm form, PersonalizationField field) {
        if (form.getFieldType() == FieldType.QUANTITY_SELECT
                && !stores.findByStoreId(storeId).orElseThrow().getEffectivePlan().supportsQuantityOptions())
            throw new IllegalArgumentException("quantity.plan.unavailable");
        if (form.getFieldType() == FieldType.FILE_UPLOAD) {
            if (form.getMaxFiles() < 1 || form.getMaxFiles() > 5) throw new IllegalArgumentException("upload.files.invalid");
            if (form.getMaxFiles() > 1 && stores.findByStoreId(storeId).orElseThrow().getEffectivePlan() != br.com.nuvemcustomfields.entity.PlanType.PREMIUM_ULTRA)
                throw new IllegalArgumentException("upload.multiple.ultra");
            if (!buyerUploads.usage(storeId).acceptsUploads()) throw new IllegalArgumentException("upload.unavailable");
            if (field.getFieldType() != FieldType.FILE_UPLOAD || !BuyerUploadService.formats(field.getOptionsText()).equals(BuyerUploadService.formats(form.getOptionsText()))) {
                var formats = BuyerUploadService.formatsForEditor(form.getOptionsText(), expandedUploads());
                form.setOptionsText(String.join("\n", formats.stream().sorted().toList()));
            }
        }
        if (form.getFieldType() == FieldType.IMAGE_SELECT) {
            var store = stores.findActiveByStoreId(storeId).orElseThrow(() -> new IllegalArgumentException("image.options.invalid"));
            limits.requireImageConfiguration(store, productId, ImageOptions.parse(form.getImageOptionsJson()).size());
        }
    }

    public boolean expandedUploads() {
        return releaseFlags.enabled(GlobalReleaseFlags.Flag.NEW_UPLOAD_FORMATS);
    }

    void applyForm(PersonalizationField field, FieldForm form) {
        if (!form.isTemporalConfigurationValid()) throw new IllegalArgumentException("temporal.configuration.invalid");
        if (!form.isCheckboxSelectionsValid()) throw new IllegalArgumentException(
                form.getFieldType() == FieldType.QUANTITY_SELECT ? "quantity.limits.invalid" : "checkbox.selections.invalid");
        if (!form.isColorOptionsValid()) throw new IllegalArgumentException("color.options.invalid");
        if (!form.isMobileImageColumnsValid()) throw new IllegalArgumentException("image.mobile.columns.invalid");
        if (form.getFieldType() == FieldType.IMAGE_SELECT && !form.isImageOptionsValid())
            throw new IllegalArgumentException("image.options.invalid");
        field.setMinSelections((form.getFieldType() == FieldType.CHECKBOX || form.getFieldType() == FieldType.QUANTITY_SELECT) ? form.getMinSelections() : null);
        field.setMaxSelections((form.getFieldType() == FieldType.CHECKBOX || form.getFieldType() == FieldType.QUANTITY_SELECT) ? form.getMaxSelections() : null);
        if (form.getQuantityColumns() < 1 || form.getQuantityColumns() > 3)
            throw new IllegalArgumentException("quantity.columns.invalid");
        field.setQuantityColumns(form.getFieldType() == FieldType.QUANTITY_SELECT ? form.getQuantityColumns() : 1);
        field.setLabel(form.getLabel().strip());
        field.setFieldType(form.getFieldType());
        field.setRequired(form.isRequired() || form.getFieldType() == FieldType.SELECT);
        field.setShowImageZoom(form.isShowImageZoom());
        field.setShowColorNames(form.isShowColorNames());
        field.setMaxFiles(form.getFieldType() == FieldType.FILE_UPLOAD ? form.getMaxFiles() : 1);
        field.setMobileImageColumns(form.getFieldType() == FieldType.IMAGE_SELECT ? form.getMobileImageColumns() : null);
        field.setImageOptionsJson(form.getFieldType() == FieldType.IMAGE_SELECT
                ? ImageOptions.serialize(ImageOptions.parse(form.getImageOptionsJson())) : null);
        field.setMaxLength((form.getFieldType() == FieldType.CHECKBOX || form.getFieldType() == FieldType.QUANTITY_SELECT || form.getFieldType() == FieldType.IMAGE_SELECT) ? 100 : form.getMaxLength());
        field.setPlaceholder(form.getFieldType() == FieldType.CHECKBOX || form.getFieldType() == FieldType.QUANTITY_SELECT || form.getPlaceholder() == null || form.getPlaceholder().isBlank() ? null : form.getPlaceholder().strip());
        field.setValidationPattern(form.getFieldType() == FieldType.CHECKBOX || form.getFieldType() == FieldType.QUANTITY_SELECT || form.getFieldType() == FieldType.IMAGE_SELECT || form.getValidationPattern() == null || form.getValidationPattern().isBlank()
                ? null
                : form.getValidationPattern().strip());
        field.setOptionsText(form.getOptionsText() == null || form.getOptionsText().isBlank()
                ? null
                : form.getOptionsText().strip());
        if (form.getFieldType() == FieldType.FILE_UPLOAD) {
            field.setOptionsText(String.join("\n", BuyerUploadService.formats(form.getOptionsText()).stream().sorted().toList()));
            field.setMaxLength(100);
            field.setValidationPattern(null);
        }
        boolean temporal = form.getFieldType().isTemporal();
        field.setTemporalMin(temporal ? TemporalFieldConfiguration.optional(form.getTemporalMin()) : null);
        field.setTemporalMax(temporal ? TemporalFieldConfiguration.optional(form.getTemporalMax()) : null);
        field.setTemporalDays(temporal && form.getFieldType() != FieldType.TIME
                ? TemporalFieldConfiguration.normalizeDays(form.getTemporalDays()) : null);
        field.setTemporalZone(form.getFieldType() == FieldType.DATE_TIME
                ? TemporalFieldConfiguration.optional(form.getTemporalZone()) : null);
        if (temporal) {
            field.setOptionsText(null);
            field.setPlaceholder(null);
            field.setValidationPattern(null);
        }
        field.setSortOrder(form.getSortOrder() == null ? 0 : form.getSortOrder());
        if (form.getFieldType() == FieldType.COLOR_SELECT) {
            field.setOptionsText(ColorOptions.normalize(form.getOptionsText()));
            field.setMaxLength(100); field.setValidationPattern(null); field.setPlaceholder(null);
        }
    }

    @Transactional
    public void reorderFields(Long storeId, Long productId, List<Long> ids) {
        reorderFields(storeId, productId, ids, null);
    }

    @Transactional
    public void reorderFields(Long storeId, Long productId, List<Long> ids, Long variantId) {
        images.lockStore(storeId);
        var current = requireRuleWithFields(storeId, productId).fieldsForVariant(variantId);
        var expected = current.stream().map(PersonalizationField::getId).collect(java.util.stream.Collectors.toSet());
        if (ids == null || ids.size() != expected.size() || !expected.equals(new java.util.HashSet<>(ids)))
            throw new IllegalArgumentException("fields.order.invalid");
        for (var field : current) field.setSortOrder(ids.indexOf(field.getId()));
        fieldRepository.saveAllAndFlush(current);
        if (storefrontCache != null) storefrontCache.invalidateStoreAfterCommit(storeId);
    }
}
