package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import java.util.List;
import java.util.Objects;

public final class FieldVisibilityConditions {
    static final String INVALID = "field.conditions.invalid";
    static final String TEMPLATE = "field.conditions.template";

    private FieldVisibilityConditions() {}

    public static boolean configured(PersonalizationField field) {
        return field.getConditionSourceId() != null || field.getConditionOption() != null;
    }

    static void requireTemplateCompatible(List<PersonalizationField> fields) {
        if (fields.stream().anyMatch(FieldVisibilityConditions::configured)) {
            throw new StoreTemplateService.Invalid(TEMPLATE);
        }
    }

    static void validate(List<PersonalizationField> fields) {
        for (var target : fields) {
            if (!configured(target)) continue;
            Long sourceId = target.getConditionSourceId();
            String option = target.getConditionOption();
            if (target.getFieldType() != FieldType.TEXT || sourceId == null || option == null
                    || Objects.equals(sourceId, target.getId())) invalid();

            var source = fields.stream().filter(field -> sourceId.equals(field.getId())).findFirst().orElse(null);
            if (source == null || !Objects.equals(source.getVariantId(), target.getVariantId())
                    || source.getFieldType() != FieldType.SELECT || configured(source)
                    || source.options().stream().filter(option::equals).count() != 1) invalid();

            requireUniqueProperty(fields, source);
            requireUniqueProperty(fields, target);
        }
    }

    private static void requireUniqueProperty(List<PersonalizationField> fields, PersonalizationField field) {
        String key = FieldResponse.propertyName(field.getLabel());
        if (fields.stream().anyMatch(other -> other != field
                && Objects.equals(other.getVariantId(), field.getVariantId())
                && key.equals(FieldResponse.propertyName(other.getLabel())))) invalid();
    }

    private static void invalid() {
        throw new IllegalArgumentException(INVALID);
    }
}
