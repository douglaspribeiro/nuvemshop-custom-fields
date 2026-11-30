package br.com.nuvemcustomfields.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "order_production_status")
public class OrderProductionStatus {
    public enum State {
        PENDING, IN_PRODUCTION, PRODUCED;

        public String messageKey() {
            return "production.status." + name();
        }
    }

    @EmbeddedId
    private StoreOrderSalesId id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private State status;

    @Column(nullable = false)
    private Instant updatedAt;

    protected OrderProductionStatus() {}
}
