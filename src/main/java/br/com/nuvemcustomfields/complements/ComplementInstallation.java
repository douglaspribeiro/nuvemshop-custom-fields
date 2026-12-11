package br.com.nuvemcustomfields.complements;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "complement_installations")
public class ComplementInstallation {
    @Id
    private Long storeId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String accessToken;

    @Column(columnDefinition = "TEXT")
    private String scope;

    protected ComplementInstallation() {}

    ComplementInstallation(Long storeId, String accessToken, String scope) {
        this.storeId = storeId;
        this.accessToken = accessToken;
        this.scope = scope;
    }

    String accessToken() { return accessToken; }
    String scope() { return scope; }
}
