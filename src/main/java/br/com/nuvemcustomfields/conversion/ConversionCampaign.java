package br.com.nuvemcustomfields.conversion;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "conversion_campaigns")
class ConversionCampaign {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 36)
    private String installationId;

    @Column(nullable = false)
    private long draftRevision;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "title", column = @Column(name = "draft_title", nullable = false, length = 80)),
            @AttributeOverride(name = "message", column = @Column(name = "draft_message", nullable = false, length = 240)),
            @AttributeOverride(name = "background", column = @Column(name = "draft_background", nullable = false, length = 7)),
            @AttributeOverride(name = "foreground", column = @Column(name = "draft_foreground", nullable = false, length = 7))
    })
    private CampaignCopy draft;

    @ElementCollection
    @CollectionTable(name = "conversion_draft_products", joinColumns = @JoinColumn(name = "campaign_id"))
    @Column(name = "product_id", nullable = false)
    private Set<Long> draftProducts = new HashSet<>();

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "title", column = @Column(name = "published_title", length = 80)),
            @AttributeOverride(name = "message", column = @Column(name = "published_message", length = 240)),
            @AttributeOverride(name = "background", column = @Column(name = "published_background", length = 7)),
            @AttributeOverride(name = "foreground", column = @Column(name = "published_foreground", length = 7))
    })
    private CampaignCopy published;

    @ElementCollection
    @CollectionTable(name = "conversion_published_products", joinColumns = @JoinColumn(name = "campaign_id"))
    @Column(name = "product_id", nullable = false)
    private Set<Long> publishedProducts = new HashSet<>();

    private Long draftComplementId;
    private Long publishedComplementId;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "startsAt", column = @Column(name = "draft_banner_starts_at")),
            @AttributeOverride(name = "endsAt", column = @Column(name = "draft_banner_ends_at")),
            @AttributeOverride(name = "linkUrl", column = @Column(name = "draft_banner_link_url", length = 512)),
            @AttributeOverride(name = "linkLabel", column = @Column(name = "draft_banner_link_label", length = 60)),
            @AttributeOverride(name = "countdown", column = @Column(name = "draft_banner_countdown")),
            @AttributeOverride(name = "shippingCondition", column = @Column(name = "draft_banner_shipping_condition", length = 160))
    })
    private CampaignBanner draftBanner;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "startsAt", column = @Column(name = "published_banner_starts_at")),
            @AttributeOverride(name = "endsAt", column = @Column(name = "published_banner_ends_at")),
            @AttributeOverride(name = "linkUrl", column = @Column(name = "published_banner_link_url", length = 512)),
            @AttributeOverride(name = "linkLabel", column = @Column(name = "published_banner_link_label", length = 60)),
            @AttributeOverride(name = "countdown", column = @Column(name = "published_banner_countdown")),
            @AttributeOverride(name = "shippingCondition", column = @Column(name = "published_banner_shipping_condition", length = 160))
    })
    private CampaignBanner publishedBanner;

    private Instant publishedAt;

    @Column(nullable = false)
    private boolean enabled;

    protected ConversionCampaign() {}

    ConversionCampaign(String installationId, CampaignCopy copy, Set<Long> products) {
        this(installationId, copy, products, null);
    }

    ConversionCampaign(String installationId, CampaignCopy copy, Set<Long> products, Long complementId) {
        this(installationId, copy, products, complementId, null);
    }

    ConversionCampaign(String installationId, CampaignCopy copy, Set<Long> products, Long complementId, CampaignBanner banner) {
        this.installationId = installationId;
        edit(0, copy, products, complementId, banner);
    }

    Long id() { return id; }
    long draftRevision() { return draftRevision; }
    CampaignCopy draft() { return draft; }
    CampaignCopy published() { return published; }
    Set<Long> draftProducts() { return Set.copyOf(draftProducts); }
    Long draftComplementId() { return draftComplementId; }
    Long publishedComplementId() { return publishedComplementId; }
    CampaignBanner draftBanner() { return draftBanner; }
    CampaignBanner publishedBanner() { return publishedBanner; }
    Instant publishedAt() { return publishedAt; }
    boolean enabled() { return enabled; }

    boolean pendingChanges() {
        return published != null && (!published.equals(draft) || !publishedProducts.equals(draftProducts)
                || !java.util.Objects.equals(draftComplementId, publishedComplementId)
                || !java.util.Objects.equals(draftBanner, publishedBanner));
    }

    void edit(long expectedRevision, CampaignCopy copy, Set<Long> products) {
        edit(expectedRevision, copy, products, draftComplementId);
    }

    void edit(long expectedRevision, CampaignCopy copy, Set<Long> products, Long complementId) {
        edit(expectedRevision, copy, products, complementId, draftBanner);
    }

    void edit(long expectedRevision, CampaignCopy copy, Set<Long> products, Long complementId, CampaignBanner banner) {
        requireRevision(expectedRevision);
        if (!copy.equals(draft) || !products.equals(draftProducts)
                || !java.util.Objects.equals(draftComplementId, complementId) || !java.util.Objects.equals(draftBanner, banner)) {
            draftBanner = banner;
            draftComplementId = complementId;
            draft = copy;
            draftProducts.clear();
            draftProducts.addAll(products);
            draftRevision++;
        }
    }

    void publish(long expectedRevision, Instant now) {
        requireRevision(expectedRevision);
        if (!enabled || pendingChanges()) {
            published = draft;
            publishedBanner = draftBanner;
            publishedComplementId = draftComplementId;
            publishedProducts.clear();
            publishedProducts.addAll(draftProducts);
            publishedAt = now;
            enabled = true;
        }
    }

    void pause() {
        enabled = false;
    }

    void requireRevision(long expectedRevision) {
        if (draftRevision != expectedRevision) {
            throw new CampaignCopy.Invalid("conversion.error.stale");
        }
    }
}
