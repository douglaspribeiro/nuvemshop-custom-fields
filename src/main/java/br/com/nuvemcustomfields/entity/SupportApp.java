package br.com.nuvemcustomfields.entity;

public enum SupportApp {
    CUSTOM_FIELDS("Campos Personalizados"),
    COMPLEMENTS("Complementos de Produto"),
    RESTOCK("Avise-me");

    private final String displayName;

    SupportApp(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
