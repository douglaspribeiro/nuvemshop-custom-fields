package br.com.nuvemcustomfields.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "store_sales_sync")
public class StoreSalesSync {

    public static final String RETRY_PENDING = "RETRY_PENDING";

    public enum AccessIssue {
        AUTH_REQUIRED, PLATFORM_BLOCKED, PERMISSION_REQUIRED;

        public static AccessIssue fromStatus(int status) {
            return switch (status) {
                case 401 -> AUTH_REQUIRED;
                case 402 -> PLATFORM_BLOCKED;
                case 403 -> PERMISSION_REQUIRED;
                default -> null;
            };
        }
    }

    @Id
    private Long storeId;

    @Column(nullable = false)
    private boolean complete;

    @Column(nullable = false)
    private boolean personalizedValueBackfilled;

    private Instant historicalThrough;

    public Instant getHistoricalThrough() { return historicalThrough; }
    public void setHistoricalThrough(Instant value) { historicalThrough = value; }

    public String issueLabel() {
        return issueLabel(lastError);
    }

    public static String issueLabel(String lastError) {
        if (lastError == null) return null;
        return switch (lastError) {
            case "AUTH_REQUIRED", "Unauthorized" -> "Reconectar loja: token recusado pela Nuvemshop";
            case "PLATFORM_BLOCKED", "Payment Required" -> "Acesso ao app bloqueado pela Nuvemshop (402)";
            case "PERMISSION_REQUIRED", "Forbidden" -> "Permissão de leitura de pedidos recusada";
            case RETRY_PENDING -> "Acesso restabelecido; aguardando sincronização";
            case "RATE_LIMITED" -> "Limite de consultas da Nuvemshop; nova tentativa automática";
            default -> "Falha na consulta de pedidos; verificar integração";
        };
    }

    public AccessIssue accessIssue() {
        if (lastError == null) return null;
        return switch (lastError) {
            case "AUTH_REQUIRED", "Unauthorized" -> AccessIssue.AUTH_REQUIRED;
            case "PLATFORM_BLOCKED", "Payment Required" -> AccessIssue.PLATFORM_BLOCKED;
            case "PERMISSION_REQUIRED", "Forbidden" -> AccessIssue.PERMISSION_REQUIRED;
            default -> null;
        };
    }

    private Instant lastAttemptAt;
    private Instant lastSyncedAt;

    @Column(length = 500)
    private String lastError;

    protected StoreSalesSync() {
    }

    public StoreSalesSync(Long storeId) {
        this.storeId = storeId;
    }

    public Long getStoreId() {
        return storeId;
    }

    public boolean isComplete() {
        return complete;
    }

    public void setComplete(boolean complete) {
        this.complete = complete;
    }

    public boolean isPersonalizedValueBackfilled() {
        return personalizedValueBackfilled;
    }

    public void setPersonalizedValueBackfilled(boolean personalizedValueBackfilled) {
        this.personalizedValueBackfilled = personalizedValueBackfilled;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public void setLastAttemptAt(Instant lastAttemptAt) {
        this.lastAttemptAt = lastAttemptAt;
    }

    public Instant getLastSyncedAt() {
        return lastSyncedAt;
    }

    public void setLastSyncedAt(Instant lastSyncedAt) {
        this.lastSyncedAt = lastSyncedAt;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }
}
