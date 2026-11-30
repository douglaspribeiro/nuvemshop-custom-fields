package br.com.nuvemcustomfields.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

@Embeddable
public class EmailDispatchOnceGuardId implements Serializable {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "email_type", nullable = false, length = 64)
    private String emailType;

    protected EmailDispatchOnceGuardId() {}

    public EmailDispatchOnceGuardId(Long storeId, String emailType) {
        this.storeId = storeId;
        this.emailType = emailType;
    }

    public Long getStoreId() { return storeId; }
    public String getEmailType() { return emailType; }

    @Override
    public boolean equals(Object other) {
        return other instanceof EmailDispatchOnceGuardId id
                && Objects.equals(storeId, id.storeId)
                && Objects.equals(emailType, id.emailType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(storeId, emailType);
    }
}
