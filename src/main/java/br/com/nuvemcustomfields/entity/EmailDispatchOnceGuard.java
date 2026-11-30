package br.com.nuvemcustomfields.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "email_dispatch_once_guard")
public class EmailDispatchOnceGuard {

    @EmbeddedId
    private EmailDispatchOnceGuardId id;

    @Column(name = "source_key", length = 120)
    private String sourceKey;

    @Column(name = "reserved_at", nullable = false)
    private Instant reservedAt;

    @Column(name = "dispatched_at")
    private Instant dispatchedAt;

    protected EmailDispatchOnceGuard() {}

    public EmailDispatchOnceGuardId getId() { return id; }
    public String getSourceKey() { return sourceKey; }
    public Instant getReservedAt() { return reservedAt; }
    public Instant getDispatchedAt() { return dispatchedAt; }
}
