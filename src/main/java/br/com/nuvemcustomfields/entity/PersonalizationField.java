package br.com.nuvemcustomfields.entity;

import br.com.nuvemcustomfields.config.StorefrontCacheEntityListener;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.Arrays;
import java.util.List;

@Entity
@EntityListeners(StorefrontCacheEntityListener.class)
@Table(name = "personalization_fields")
public class PersonalizationField {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rule_id", nullable = false)
    private PersonalizationRule rule;

    @Column(nullable = false, length = 100)
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(name = "field_type", nullable = false, length = 30)
    private FieldType fieldType = FieldType.TEXT;

    @Column(nullable = false)
    private boolean required;

    @Column(name = "max_length", nullable = false)
    private Integer maxLength = 100;

    @Column(length = 150)
    private String placeholder;

    @Column(name = "validation_pattern", length = 255)
    private String validationPattern;

    @Column(name = "condition_source_id")
    private Long conditionSourceId;
    @Column(name = "condition_option", columnDefinition = "TEXT")
    private String conditionOption;

    public Long getConditionSourceId() { return conditionSourceId; }
    public void setConditionSourceId(Long value) { conditionSourceId = value; }
    public String getConditionOption() { return conditionOption; }
    public void setConditionOption(String value) { conditionOption = value; }

    @Column(name = "options_text", columnDefinition = "TEXT")
    private String optionsText;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder = 0;

    @Column(name = "image_options_json", columnDefinition = "TEXT")
    private String imageOptionsJson;

    @Column(name = "show_image_zoom", nullable = false)
    @org.hibernate.annotations.ColumnDefault("true")
    private boolean showImageZoom = true;
    @Column(name = "show_color_names", nullable = false)
    @org.hibernate.annotations.ColumnDefault("true")
    private boolean showColorNames = true;
    public boolean isShowColorNames() { return showColorNames; }
    public void setShowColorNames(boolean value) { showColorNames = value; }

    @Column(name = "mobile_image_columns")
    private Integer mobileImageColumns;
    @Column(name = "min_selections")
    private Integer minSelections;
    @Column(name = "max_selections")
    private Integer maxSelections;
    @Column(name = "variant_id")
    private Long variantId;

    public Long getVariantId() { return variantId; }
    public void setVariantId(Long variantId) { this.variantId = variantId; }

    @Column(name = "temporal_min", length = 20)
    private String temporalMin;
    @Column(name = "temporal_max", length = 20)
    private String temporalMax;
    @Column(name = "temporal_days", length = 20)
    private String temporalDays;
    @Column(name = "temporal_zone", length = 80)
    private String temporalZone;

    public String getTemporalMin() { return temporalMin; }
    public void setTemporalMin(String value) { temporalMin = value; }
    public String getTemporalMax() { return temporalMax; }
    public void setTemporalMax(String value) { temporalMax = value; }
    public String getTemporalDays() { return temporalDays; }
    public void setTemporalDays(String value) { temporalDays = value; }
    public String getTemporalZone() { return temporalZone; }
    public void setTemporalZone(String value) { temporalZone = value; }

    @Column(name = "quantity_columns", nullable = false)
    @org.hibernate.annotations.ColumnDefault("1")
    private Integer quantityColumns = 1;
    public Integer getQuantityColumns() { return quantityColumns == null ? 1 : quantityColumns; }
    public void setQuantityColumns(Integer value) { quantityColumns = value == null ? 1 : value; }

    public Integer getMinSelections() { return minSelections; }
    public void setMinSelections(Integer value) { minSelections = value; }
    public Integer getMaxSelections() { return maxSelections; }
    public void setMaxSelections(Integer value) { maxSelections = value; }

    @org.hibernate.annotations.ColumnDefault("1")
    @jakarta.persistence.Column(name = "max_files", nullable = false)
    private Integer maxFiles = 1;
    public Integer getMaxFiles() { return maxFiles == null ? 1 : maxFiles; }
    public void setMaxFiles(Integer value) { maxFiles = value == null ? 1 : value; }
    public Integer getMobileImageColumns() { return mobileImageColumns; }
    public void setMobileImageColumns(Integer value) { mobileImageColumns = value; }

    public boolean isShowImageZoom() { return showImageZoom; }
    public void setShowImageZoom(boolean value) { showImageZoom = value; }

    public String getImageOptionsJson() { return imageOptionsJson; }
    public void setImageOptionsJson(String value) { imageOptionsJson = value; }
    public java.util.List<br.com.nuvemcustomfields.dto.ImageOption> imageOptions() {
        return br.com.nuvemcustomfields.service.ImageOptions.parse(imageOptionsJson);
    }

    public Long getId() {
        return id;
    }

    public PersonalizationRule getRule() {
        return rule;
    }

    public void setRule(PersonalizationRule rule) {
        this.rule = rule;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public FieldType getFieldType() {
        return fieldType;
    }

    public void setFieldType(FieldType fieldType) {
        this.fieldType = fieldType;
    }

    public boolean isRequired() {
        return required;
    }

    public void setRequired(boolean required) {
        this.required = required;
    }

    public Integer getMaxLength() {
        return maxLength;
    }

    public void setMaxLength(Integer maxLength) {
        this.maxLength = maxLength;
    }

    public String getPlaceholder() {
        return placeholder;
    }

    public void setPlaceholder(String placeholder) {
        this.placeholder = placeholder;
    }

    public String getValidationPattern() {
        return validationPattern;
    }

    public void setValidationPattern(String validationPattern) {
        this.validationPattern = validationPattern;
    }

    public String getOptionsText() {
        return optionsText;
    }

    public void setOptionsText(String optionsText) {
        this.optionsText = optionsText;
    }

    public List<String> options() {
        if (fieldType == FieldType.COLOR_SELECT) return br.com.nuvemcustomfields.service.ColorOptions.parse(optionsText).stream().map(br.com.nuvemcustomfields.service.ColorOptions.Option::label).toList();
        if (fieldType == FieldType.IMAGE_SELECT) return imageOptions().stream().map(br.com.nuvemcustomfields.dto.ImageOption::label).toList();
        if (optionsText == null || optionsText.isBlank()) {
            return List.of();
        }
        return Arrays.stream(optionsText.split("\\R"))
                .map(String::strip)
                .filter(option -> !option.isBlank())
                .toList();
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }
}
