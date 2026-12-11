package br.com.nuvemcustomfields.entity;

import br.com.nuvemcustomfields.config.StorefrontCacheEntityListener;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Embedded;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.DynamicUpdate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@DynamicUpdate
@EntityListeners(StorefrontCacheEntityListener.class)
@Table(
        name = "personalization_rules",
        uniqueConstraints = @UniqueConstraint(name = "uq_store_product", columnNames = {"store_id", "product_id"})
)
public class PersonalizationRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "product_name")
    private String productName;

    @Column(nullable = false)
    private boolean enabled = true;

    // NC-04 owns this flag. Never change the merchant's enabled intent.
    @Column(name = "plan_paused", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    private boolean planPaused;
    @Column(name = "plan_paused_at")
    private Instant planPausedAt;
    @Column(name = "plan_eligibility_evidence", columnDefinition = "TEXT")
    private String planEligibilityEvidence;
    @Column(name = "plan_eligibility_evaluated_at")
    private Instant planEligibilityEvaluatedAt;

    public boolean isPlanPaused() { return planPaused; }
    public Instant getPlanPausedAt() { return planPausedAt; }
    public String getPlanEligibilityEvidence() { return planEligibilityEvidence; }
    public Instant getPlanEligibilityEvaluatedAt() { return planEligibilityEvaluatedAt; }
    public void recordPlanEligibility(String evidence) {
        if (!java.util.Objects.equals(evidence, planEligibilityEvidence)) {
            planEligibilityEvidence = evidence;
            planEligibilityEvaluatedAt = Instant.now();
        }
    }
    public void setPlanPaused(boolean paused) {
        if (paused != planPaused) planPausedAt = paused ? Instant.now() : null;
        planPaused = paused;
    }

    @Column(name = "variant_restricted", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    private boolean variantRestricted;

    @Column(name = "personalization_variant_ids", columnDefinition = "TEXT")
    private String personalizationVariantIds;

    public boolean isVariantRestricted() { return variantRestricted; }
    public void setVariantRestricted(boolean restricted) { this.variantRestricted = restricted; }
    public List<Long> getVariantIds() {
        if (personalizationVariantIds == null || personalizationVariantIds.isBlank()) return List.of();
        return java.util.Arrays.stream(personalizationVariantIds.split(",")).map(Long::valueOf).toList();
    }
    public void setVariantIds(List<Long> ids) {
        personalizationVariantIds = ids.stream().distinct().sorted().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
    }

    public boolean usesIndependentVariants() {
        return variantRestricted && getVariantIds().isEmpty();
    }

    public List<PersonalizationField> fieldsForVariant(Long variantId) {
        return fields.stream().filter(field -> java.util.Objects.equals(field.getVariantId(), variantId)).toList();
    }

    public List<PersonalizationField> activeFields() {
        boolean independent = usesIndependentVariants();
        return fields.stream().filter(field -> (field.getVariantId() != null) == independent).toList();
    }

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @OneToMany(mappedBy = "rule", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<PersonalizationField> fields = new ArrayList<>();

    @Embedded
    private LivePreview livePreview;

    @Column(name = "preview_faces_json", columnDefinition = "TEXT")
    private String livePreviewFacesJson;

    public String getLivePreviewFacesJson() { return livePreviewFacesJson; }
    public void setLivePreviewFacesJson(String json) { this.livePreviewFacesJson = json; }

    public LivePreview getLivePreview() { return livePreview; }
    public void setLivePreview(LivePreview livePreview) { this.livePreview = livePreview; }

    public Long getId() {
        return id;
    }

    public Long getStoreId() {
        return storeId;
    }

    public void setStoreId(Long storeId) {
        this.storeId = storeId;
    }

    public Long getProductId() {
        return productId;
    }

    public void setProductId(Long productId) {
        this.productId = productId;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String productName) {
        this.productName = productName;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public List<PersonalizationField> getFields() {
        return fields;
    }
}
