package br.com.nuvemcustomfields.entity;

public enum FieldType {
    TEXT,
    NUMBER,
    SELECT,
    IMAGE_SELECT,
    COLOR_SELECT,
    CHECKBOX,
    QUANTITY_SELECT,
    TEXTAREA,
    FILE_UPLOAD,
    DATE,
    TIME,
    DATE_TIME;

    public boolean isTemporal() {
        return this == DATE || this == TIME || this == DATE_TIME;
    }
}
