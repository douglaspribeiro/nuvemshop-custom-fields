package br.com.nuvemcustomfields.dto;

import br.com.nuvemcustomfields.entity.FieldType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class FieldForm {

    @NotBlank
    private String label;

    private Long conditionSourceId;
    private String conditionOption;
    private boolean conditionEdited;

    public Long getConditionSourceId() { return conditionSourceId; }
    public void setConditionSourceId(Long value) { conditionSourceId = value; }
    public String getConditionOption() { return conditionOption; }
    public void setConditionOption(String value) { conditionOption = value; }

    public boolean isConditionEdited() { return conditionEdited; }
    public void setConditionEdited(boolean value) { conditionEdited = value; }

    private String temporalMin;
    private String temporalMax;
    private String temporalDays;
    private String temporalZone;

    public String getTemporalMin() { return temporalMin; }
    public void setTemporalMin(String value) { temporalMin = value; }
    public String getTemporalMax() { return temporalMax; }
    public void setTemporalMax(String value) { temporalMax = value; }
    public String getTemporalDays() { return temporalDays; }
    public void setTemporalDays(String value) { temporalDays = value; }
    public String getTemporalZone() { return temporalZone; }
    public void setTemporalZone(String value) { temporalZone = value; }

    @AssertTrue(message = "temporal.configuration.invalid")
    public boolean isTemporalConfigurationValid() {
        return br.com.nuvemcustomfields.service.TemporalFieldConfiguration.isValid(
                fieldType, temporalMin, temporalMax, temporalDays, temporalZone);
    }

    @NotNull
    private FieldType fieldType = FieldType.TEXT;

    private boolean required;

    @Min(1)
    @Max(500)
    private Integer maxLength = 100;

    private String placeholder;

    private String validationPattern;

    private String optionsText;
    private Integer minSelections;
    private Integer maxSelections;
    @Min(value = 1, message = "quantity.columns.invalid")
    @Max(value = 3, message = "quantity.columns.invalid")
    private Integer quantityColumns = 1;
    public Integer getQuantityColumns() { return quantityColumns == null ? 1 : quantityColumns; }
    public void setQuantityColumns(Integer value) { quantityColumns = value == null ? 1 : value; }

    public Integer getMinSelections() { return minSelections; }
    public void setMinSelections(Integer value) { minSelections = value; }
    public Integer getMaxSelections() { return maxSelections; }
    public void setMaxSelections(Integer value) { maxSelections = value; }

    @AssertTrue(message = "checkbox.selections.invalid")
    public boolean isCheckboxSelectionsValid() {
        if (fieldType != FieldType.CHECKBOX && fieldType != FieldType.QUANTITY_SELECT) return true;
        if (fieldType == FieldType.CHECKBOX && minSelections == null && maxSelections == null) return true;
        long count = optionsText == null ? 0 : optionsText.lines().map(String::strip)
                .filter(value -> !value.isBlank()).distinct().count();
        boolean quantities = fieldType == FieldType.QUANTITY_SELECT;
        return count > 0 && (minSelections == null || minSelections >= 0 && (quantities || minSelections <= count))
                && (maxSelections == null || maxSelections >= 1 && (quantities || maxSelections <= count))
                && (minSelections == null || maxSelections == null || minSelections <= maxSelections);
    }

    @AssertTrue(message = "color.options.invalid")
    public boolean isColorOptionsValid() {
        if (fieldType != FieldType.COLOR_SELECT) return true;
        try { br.com.nuvemcustomfields.service.ColorOptions.parse(optionsText); return true; }
        catch (IllegalArgumentException error) { return false; }
    }
    private String imageOptionsJson;
    private boolean showImageZoom = true;
    private boolean showColorNames = true;
    public boolean isShowColorNames() { return showColorNames; }
    public void setShowColorNames(boolean value) { showColorNames = value; }
    private Integer mobileImageColumns;
    @Min(1) @Max(5)
    private Integer maxFiles = 1;
    public Integer getMaxFiles() { return maxFiles == null ? 1 : maxFiles; }
    public void setMaxFiles(Integer value) { maxFiles = value == null ? 1 : value; }
    public Integer getMobileImageColumns() { return mobileImageColumns; }
    public void setMobileImageColumns(Integer value) { mobileImageColumns = value; }
    @AssertTrue(message = "image.mobile.columns.invalid")
    public boolean isMobileImageColumnsValid() {
        return mobileImageColumns == null || mobileImageColumns == 2 || mobileImageColumns == 3;
    }
    public boolean isShowImageZoom() { return showImageZoom; }
    public void setShowImageZoom(boolean value) { showImageZoom = value; }
    public String getImageOptionsJson() { return imageOptionsJson; }
    public void setImageOptionsJson(String value) { imageOptionsJson = value; }
    @AssertTrue(message = "image.options.invalid")
    public boolean isImageOptionsValid() {
        if (fieldType != FieldType.IMAGE_SELECT) return true;
        try { return !br.com.nuvemcustomfields.service.ImageOptions.parse(imageOptionsJson).isEmpty(); }
        catch (IllegalArgumentException e) { return false; }
    }

    @Min(0)
    private Integer sortOrder = 0;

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

    @AssertTrue(message = "Regex invalida")
    public boolean isValidationPatternValid() {
        if ((fieldType != null && fieldType.isTemporal()) || fieldType == FieldType.COLOR_SELECT || fieldType == FieldType.CHECKBOX || fieldType == FieldType.QUANTITY_SELECT || fieldType == FieldType.FILE_UPLOAD || validationPattern == null || validationPattern.isBlank()) {
            return true;
        }
        try {
            Pattern.compile(validationPattern);
            return true;
        } catch (PatternSyntaxException exception) {
            return false;
        }
    }

    public String getOptionsText() {
        return optionsText;
    }

    public void setOptionsText(String optionsText) {
        this.optionsText = optionsText;
    }

    @AssertTrue(message = "Informe ao menos uma opcao para SELECT")
    public boolean isSelectOptionsValid() {
        return fieldType != FieldType.SELECT || (optionsText != null && !optionsText.isBlank());
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }
}
