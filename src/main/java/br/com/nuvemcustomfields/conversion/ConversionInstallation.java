package br.com.nuvemcustomfields.conversion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

@Entity
@Table(name = "conversion_installations")
class ConversionInstallation {
    @Id
    @Column(length = 36)
    private String id;

    @Column(nullable = false, unique = true)
    private long storeId;

    @Column(nullable = false, length = 64)
    private String timeZone;

    private Instant revokedAt;

    protected ConversionInstallation() {}

    ConversionInstallation(long storeId, ZoneId zone) {
        id = UUID.randomUUID().toString();
        this.storeId = storeId;
        timeZone = zone.getId();
    }

    String id() { return id; }
    ZoneId zone() { return ZoneId.of(timeZone); }
    boolean active() { return revokedAt == null; }

    void revoke(Instant now) {
        if (active()) {
            revokedAt = now;
        }
    }
}
