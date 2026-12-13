package br.com.nuvemcustomfields.dto;

import br.com.nuvemcustomfields.entity.FieldType;
import com.fasterxml.jackson.annotation.JsonInclude;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.service.TemporalFieldConfiguration;

import java.util.List;

public record FieldResponse(
        String label,
        FieldType fieldType,
        boolean required,
        Integer maxLength,
        String placeholder,
        String validationPattern,
        String propertyName,
        List<String> options,
        List<ImageOptionResponse> imageOptions,
        boolean showImageZoom,
        Integer mobileImageColumns,
        Long id,
        int maxFiles,
        long maxFileBytes,
        List<br.com.nuvemcustomfields.service.ColorOptions.Option> colorOptions,
        boolean showColorNames,
        Integer minSelections,
        Integer maxSelections,
        Integer quantityColumns,
        String temporalMin,
        String temporalMax,
        String temporalDays,
        String temporalZone,
        @JsonInclude(JsonInclude.Include.NON_NULL) VisibilityCondition visibilityCondition
) {
    // Resolve relative limits when serving the response, including on cache hits.
    public String temporalMin() {
        return TemporalFieldConfiguration.resolveBound(fieldType, temporalMin, temporalZone, false);
    }

    public String temporalMax() {
        return TemporalFieldConfiguration.resolveBound(fieldType, temporalMax, temporalZone, true);
    }

    public FieldResponse(String label, FieldType type, boolean required, Integer maxLength, String placeholder,
            String pattern, String property, List<String> options, List<ImageOptionResponse> images, boolean zoom, Integer columns,
            Long id, int maxFiles, long maxFileBytes) {
        this(label,type,required,maxLength,placeholder,pattern,property,options,images,zoom,columns,id,maxFiles,maxFileBytes,List.of(),true,null,null,1,null,null,null,null,null);
    }
    public FieldResponse(String label, FieldType type, boolean required, Integer maxLength, String placeholder,
            String pattern, String property, List<String> options, List<ImageOptionResponse> images, boolean zoom, Integer columns) {
        this(label,type,required,maxLength,placeholder,pattern,property,options,images,zoom,columns,null,1,10_000_000L);
    }

    public static FieldResponse from(PersonalizationField field) { return from(field, 25); }
    public static FieldResponse from(PersonalizationField field, int imageOptionLimit) {
        return from(field, imageOptionLimit, br.com.nuvemcustomfields.entity.PlanType.PREMIUM_PLUS);
    }
    public static FieldResponse from(PersonalizationField field, int imageOptionLimit, br.com.nuvemcustomfields.entity.PlanType plan) {
        return from(field, imageOptionLimit, plan, (image, option) -> option);
    }

    public static FieldResponse from(PersonalizationField field, int imageOptionLimit, br.com.nuvemcustomfields.entity.PlanType plan,
            java.util.function.BiFunction<ImageOption, ImageOptionResponse, ImageOptionResponse> imageResponse) {
        return from(field, imageOptionLimit, plan, imageResponse, null);
    }

    public static FieldResponse from(PersonalizationField field, int imageOptionLimit, br.com.nuvemcustomfields.entity.PlanType plan,
            java.util.function.BiFunction<ImageOption, ImageOptionResponse, ImageOptionResponse> imageResponse, List<String> uploadFormats) {
        var images = field.getFieldType() == FieldType.IMAGE_SELECT ? field.imageOptions().stream().limit(imageOptionLimit).toList() : List.<ImageOption>of();
        return new FieldResponse(
                field.getLabel(),
                field.getFieldType(),
                field.isRequired() || field.getFieldType() == FieldType.SELECT,
                (field.getFieldType() == FieldType.FILE_UPLOAD || field.getFieldType().isTemporal()) ? null : field.getMaxLength(),
                field.getPlaceholder(),
                field.getValidationPattern(),
                field.getFieldType() == FieldType.FILE_UPLOAD ? "_ncf_file_" + field.getId() : propertyName(field.getLabel()),
                field.getFieldType() == FieldType.FILE_UPLOAD && uploadFormats != null ? uploadFormats
                        : field.getFieldType() == FieldType.IMAGE_SELECT ? images.stream().map(ImageOption::label).toList()
                        : (field.getFieldType() == FieldType.CHECKBOX || field.getFieldType() == FieldType.QUANTITY_SELECT) ? field.options().stream().distinct().toList() : field.options(),
                field.getFieldType() == FieldType.IMAGE_SELECT ? images.stream().map(option -> {
                    String url = "/public/stores/" + field.getRule().getStoreId() + "/images/" + option.id();
                    return imageResponse.apply(option, new ImageOptionResponse(option.label(), url + "?size=thumbnail", url));
                }).toList() : List.of(),
                field.isShowImageZoom(),
                field.getMobileImageColumns(),
                field.getId(),
                plan == br.com.nuvemcustomfields.entity.PlanType.PREMIUM_ULTRA ? field.getMaxFiles() : 1,
                br.com.nuvemcustomfields.service.BuyerUploadPolicy.maxFileBytes(plan),
                field.getFieldType() == FieldType.COLOR_SELECT ? br.com.nuvemcustomfields.service.ColorOptions.parse(field.getOptionsText()) : List.of(),
                field.isShowColorNames(),
                field.getMinSelections(),
                field.getMaxSelections(),
                field.getQuantityColumns(),
                field.getTemporalMin(),
                field.getTemporalMax(),
                field.getTemporalDays(),
                field.getTemporalZone(),
                field.getConditionSourceId() == null ? null
                        : new VisibilityCondition(field.getConditionSourceId(), field.getConditionOption())
        );
    }

    public record ImageOptionResponse(String label, String thumbnailUrl, String imageUrl,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String productionRef,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) java.util.Map<Long, String> productionVariantRefs) {
        public ImageOptionResponse(String label, String thumbnailUrl, String imageUrl) {
            this(label, thumbnailUrl, imageUrl, null, java.util.Map.of());
        }

        public ImageOptionResponse withProductionReference(String reference, java.util.Map<Long, String> variants) {
            return new ImageOptionResponse(label, thumbnailUrl, imageUrl, reference, java.util.Map.copyOf(variants));
        }
    }

    public record VisibilityCondition(Long sourceId, String option) {}

    public static String propertyName(String label) {
        return label.replace('[', '(').replace(']', ')').strip();
    }
}
