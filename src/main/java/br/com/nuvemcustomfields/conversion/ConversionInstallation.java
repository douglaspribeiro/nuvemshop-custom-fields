package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private PaymentSubscriptionStatus pilotSubscriptionStatus;
    private Instant pilotPeriodEnd;

    protected ConversionInstallation() {}

    ConversionInstallation(long storeId, ZoneId zone) {
        id = UUID.randomUUID().toString();
        this.storeId = storeId;
        timeZone = zone.getId();
    }

    String id() { return id; }
    ZoneId zone() { return ZoneId.of(timeZone); }
    boolean active() { return revokedAt == null; }

    enum PilotAction { REQUEST, CONFIRM, CANCEL }
    enum PilotPhase { PREVIEW, PENDING, ACTIVE, CANCEL_SCHEDULED, ENDED }
    record PilotPlan(PilotPhase phase, Instant periodEnd) {
        boolean allowsAccess() {
            return switch (phase) {
                case PREVIEW, ACTIVE, CANCEL_SCHEDULED -> true;
                case PENDING, ENDED -> false;
            };
        }
    }

    PilotPlan pilotPlan(Instant now) {
        if (pilotSubscriptionStatus == null) return new PilotPlan(PilotPhase.PREVIEW, null);
        if (pilotSubscriptionStatus == PaymentSubscriptionStatus.PENDING) return new PilotPlan(PilotPhase.PENDING, null);
        if (pilotPeriodEnd == null || !now.isBefore(pilotPeriodEnd)) return new PilotPlan(PilotPhase.ENDED, pilotPeriodEnd);
        var phase = pilotSubscriptionStatus == PaymentSubscriptionStatus.ACTIVE
                ? PilotPhase.ACTIVE : PilotPhase.CANCEL_SCHEDULED;
        return new PilotPlan(phase, pilotPeriodEnd);
    }

    boolean pilotAccess(Instant now) {
        return pilotPlan(now).allowsAccess();
    }

    void changePilotPlan(PilotAction action, Instant now) {
        var phase = pilotPlan(now).phase();
        switch (action) {
            case REQUEST -> {
                if (phase == PilotPhase.PREVIEW || phase == PilotPhase.ENDED) {
                    pilotSubscriptionStatus = PaymentSubscriptionStatus.PENDING;
                    pilotPeriodEnd = null;
                }
            }
            case CONFIRM -> {
                if (phase == PilotPhase.PENDING) {
                    pilotSubscriptionStatus = PaymentSubscriptionStatus.ACTIVE;
                    pilotPeriodEnd = now.atZone(zone()).plusMonths(1).toInstant();
                }
            }
            case CANCEL -> {
                if (phase == PilotPhase.PENDING || phase == PilotPhase.ACTIVE) {
                    pilotSubscriptionStatus = PaymentSubscriptionStatus.CANCELED;
                }
            }
        }
    }

    void revoke(Instant now) {
        if (active()) {
            revokedAt = now;
        }
    }
}
