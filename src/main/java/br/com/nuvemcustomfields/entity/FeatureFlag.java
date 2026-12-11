package br.com.nuvemcustomfields.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "feature_flags")
public class FeatureFlag {
    private static final int MAX_KEY_LENGTH = 120;

    @Id
    @Column(name = "flag_key", length = MAX_KEY_LENGTH)
    private String key;

    @Column(nullable = false)
    private boolean enabled;

    @Column(length = 500)
    private String description;

    public static String canonicalKey(String input) {
        if (input == null) return null;
        String key = input.strip();
        return key.isEmpty() || key.codePointCount(0, key.length()) > MAX_KEY_LENGTH
                || key.codePoints().anyMatch(Character::isISOControl) ? null : key;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
