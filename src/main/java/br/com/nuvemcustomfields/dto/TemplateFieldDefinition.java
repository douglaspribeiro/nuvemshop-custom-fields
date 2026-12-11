package br.com.nuvemcustomfields.dto;

import br.com.nuvemcustomfields.entity.*;

/** Definitions only. Never serialize entities, buyer values or order/upload records. */
public record TemplateFieldDefinition(String label,FieldType fieldType,boolean required,Integer maxLength,
        String placeholder,String validationPattern,String optionsText,String imageOptionsJson,
        boolean showImageZoom,Integer mobileImageColumns,Integer maxFiles,Boolean showColorNames,Integer minSelections,Integer maxSelections,Integer quantityColumns,
        String temporalMin,String temporalMax,String temporalDays,String temporalZone) {
    public TemplateFieldDefinition(String label,FieldType fieldType,boolean required,Integer maxLength,
            String placeholder,String validationPattern,String optionsText,String imageOptionsJson,
            boolean showImageZoom,Integer mobileImageColumns,Integer maxFiles,Boolean showColorNames,Integer minSelections,Integer maxSelections,Integer quantityColumns) {
        this(label,fieldType,required,maxLength,placeholder,validationPattern,optionsText,imageOptionsJson,
                showImageZoom,mobileImageColumns,maxFiles,showColorNames,minSelections,maxSelections,quantityColumns,null,null,null,null);
    }
    public TemplateFieldDefinition(String label,FieldType fieldType,boolean required,Integer maxLength,
            String placeholder,String validationPattern,String optionsText,String imageOptionsJson,
            boolean showImageZoom,Integer mobileImageColumns,Integer maxFiles,Boolean showColorNames,Integer minSelections,Integer maxSelections) {
        this(label,fieldType,required,maxLength,placeholder,validationPattern,optionsText,imageOptionsJson,
                showImageZoom,mobileImageColumns,maxFiles,showColorNames,minSelections,maxSelections,1);
    }
    public TemplateFieldDefinition(String label,FieldType fieldType,boolean required,Integer maxLength,
            String placeholder,String validationPattern,String optionsText,String imageOptionsJson,
            boolean showImageZoom,Integer mobileImageColumns,Integer maxFiles,Boolean showColorNames) {
        this(label,fieldType,required,maxLength,placeholder,validationPattern,optionsText,imageOptionsJson,
                showImageZoom,mobileImageColumns,maxFiles,showColorNames,null,null);
    }
    public TemplateFieldDefinition { if(showColorNames==null)showColorNames=true; if(quantityColumns==null)quantityColumns=1; }
    public TemplateFieldDefinition(String label,FieldType fieldType,boolean required,Integer maxLength,
            String placeholder,String validationPattern,String optionsText,String imageOptionsJson,
            boolean showImageZoom,Integer mobileImageColumns,Integer maxFiles) {
        this(label,fieldType,required,maxLength,placeholder,validationPattern,optionsText,imageOptionsJson,showImageZoom,mobileImageColumns,maxFiles,true);
    }
    public TemplateFieldDefinition(String label,FieldType fieldType,boolean required,Integer maxLength,
            String placeholder,String validationPattern,String optionsText,String imageOptionsJson,
            boolean showImageZoom,Integer mobileImageColumns) {
        this(label,fieldType,required,maxLength,placeholder,validationPattern,optionsText,imageOptionsJson,showImageZoom,mobileImageColumns,1);
    }
    public java.util.List<br.com.nuvemcustomfields.service.ColorOptions.Option> colorOptions() {return fieldType==FieldType.COLOR_SELECT?br.com.nuvemcustomfields.service.ColorOptions.parse(optionsText):java.util.List.of();}
    public java.util.List<ImageOption> imageOptions() {return fieldType==FieldType.IMAGE_SELECT?br.com.nuvemcustomfields.service.ImageOptions.parse(imageOptionsJson):java.util.List.of();}
    public static TemplateFieldDefinition from(PersonalizationField field) {
        return new TemplateFieldDefinition(field.getLabel(),field.getFieldType(),field.isRequired(),field.getMaxLength(),
                field.getPlaceholder(),field.getValidationPattern(),field.getOptionsText(),field.getImageOptionsJson(),
                field.isShowImageZoom(),field.getMobileImageColumns(),field.getMaxFiles(),field.isShowColorNames(),field.getMinSelections(),field.getMaxSelections(),field.getQuantityColumns(),
                field.getTemporalMin(),field.getTemporalMax(),field.getTemporalDays(),field.getTemporalZone());
    }
    public static TemplateFieldDefinition from(FieldForm field) {
        return new TemplateFieldDefinition(field.getLabel(),field.getFieldType(),field.isRequired(),field.getMaxLength(),
                field.getPlaceholder(),field.getValidationPattern(),field.getOptionsText(),field.getImageOptionsJson(),
                field.isShowImageZoom(),field.getMobileImageColumns(),field.getMaxFiles(),field.isShowColorNames(),field.getMinSelections(),field.getMaxSelections(),field.getQuantityColumns(),
                field.getTemporalMin(),field.getTemporalMax(),field.getTemporalDays(),field.getTemporalZone());
    }
    public FieldForm toForm(int order) {
        var form=new FieldForm();form.setLabel(label);form.setFieldType(fieldType);form.setRequired(required);
        form.setQuantityColumns(quantityColumns);
        form.setTemporalMin(temporalMin);form.setTemporalMax(temporalMax);
        form.setTemporalDays(temporalDays);form.setTemporalZone(temporalZone);
        form.setMinSelections(minSelections);form.setMaxSelections(maxSelections);
        form.setMaxLength(maxLength);form.setPlaceholder(placeholder);form.setValidationPattern(validationPattern);
        form.setOptionsText(optionsText);form.setImageOptionsJson(imageOptionsJson);form.setShowImageZoom(showImageZoom);
        form.setShowColorNames(showColorNames);form.setMaxFiles(maxFiles);form.setMobileImageColumns(mobileImageColumns);form.setSortOrder(order);return form;
    }
}
