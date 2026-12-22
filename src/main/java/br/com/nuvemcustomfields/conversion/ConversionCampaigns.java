package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class ConversionCampaigns {
    private final StoreRepository stores;
    private final ConversionInstallationRepository installations;
    private final ConversionCampaignRepository campaigns;
    private final ConversionEvents events;

    ConversionCampaigns(StoreRepository stores, ConversionInstallationRepository installations,
                        ConversionCampaignRepository campaigns, ConversionEvents events) {
        this.stores = stores;
        this.installations = installations;
        this.campaigns = campaigns;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public Panel list(ConversionSession session) {
        var owner = requireOwner(session, false);
        var entries = campaigns.findAllByInstallationIdOrderByIdDesc(session.installationId())
                .stream().map(CampaignView::of).toList();
        return new Panel(owner, entries);
    }

    @Transactional(readOnly = true)
    public Panel editPage(ConversionSession session, Long id) {
        var owner = requireOwner(session, false);
        var entries = id == null ? List.<CampaignView>of() : List.of(CampaignView.of(campaign(session, id)));
        return new Panel(owner, entries);
    }

    @Transactional
    public void save(ConversionSession session, Long id, long revision, CampaignCopy copy, Set<Long> products,
                     Long complementId, CampaignBanner banner) {
        requireOwner(session, true);
        if (products.isEmpty() || products.size() > 100 || products.stream().anyMatch(product -> product <= 0)) {
            throw new CampaignCopy.Invalid("conversion.error.products");
        }
        if (complementId != null && banner != null) {
            throw new CampaignCopy.Invalid("conversion.error.banner.complement");
        }
        if (complementId != null && (complementId <= 0 || products.contains(complementId))) {
            throw new CampaignCopy.Invalid("conversion.error.complement");
        }
        if (id == null) {
            campaigns.save(new ConversionCampaign(session.installationId(), copy, products, complementId, banner));
        } else {
            campaign(session, id).edit(revision, copy, products, complementId, banner);
        }
    }

    @Transactional
    public void publish(ConversionSession session, long id, long revision) {
        requireStore(stores.findByStoreIdForUpdate(session.storeId()));
        if (!requireInstallation(session).pilotAccess(Instant.now())) {
            throw new CampaignCopy.Invalid("conversion.pilot.accessEnded");
        }
        var campaign = campaign(session, id);
        campaign.requireRevision(revision);
        var banner = campaign.draftBanner();
        var now = Instant.now();
        if (banner != null) {
            if (!now.isBefore(banner.endsAt())) {
                throw new CampaignCopy.Invalid("conversion.error.banner.expired");
            }
            if (!campaigns.findOverlappingBanners(session.installationId(), id, campaign.draftProducts(),
                    banner.startsAt(), banner.endsAt()).isEmpty()) {
                throw new CampaignCopy.Invalid("conversion.error.banner.duplicate");
            }
        }
        campaign.publish(revision, now);
    }

    @Transactional
    public void pause(ConversionSession session, long id) {
        requireOwner(session, true);
        campaign(session, id).pause();
    }

    @Transactional
    public void revoke(ConversionSession session) {
        requireStore(stores.findByStoreIdForUpdate(session.storeId()));
        installations.findByStoreId(session.storeId())
                .filter(installation -> installation.id().equals(session.installationId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN))
                .revoke(Instant.now());
    }

    @Transactional(readOnly = true)
    public List<PublishedCampaign> published(long storeId, long productId) {
        return publishedOffers(storeId, productId).campaigns();
    }

    @Transactional(readOnly = true)
    public PublishedOffers publishedOffers(long storeId, long productId) {
        var now = Instant.now();
        return publishedInstallation(storeId, productId, now)
                .map(installation -> new PublishedOffers(
                        campaigns.findPublishedByProduct(installation.id(), productId).stream()
                                .filter(candidate -> candidate.publishedBanner() == null).map(PublishedCampaign::of).toList(),
                        installation.pilotPlan(now).periodEnd()))
                .orElseGet(() -> new PublishedOffers(List.of(), null));
    }

    @Transactional(readOnly = true)
    public BannerWindow banner(long storeId, long productId, Instant now) {
        return publishedInstallation(storeId, productId, now).map(installation -> {
            var published = campaigns.findPublishedByProduct(installation.id(), productId).stream()
                    .filter(candidate -> candidate.publishedBanner() != null).toList();
            var active = published.stream().filter(candidate -> candidate.publishedBanner().activeAt(now))
                    .findFirst().map(PublishedBanner::of).orElse(null);
            var next = published.stream().map(candidate -> candidate.publishedBanner().startsAt())
                    .filter(start -> start.isAfter(now)).min(Instant::compareTo).orElse(null);
            return new BannerWindow(now, next, active, installation.zone().getId());
        }).orElseGet(() -> new BannerWindow(now, null, null, null));
    }

    private Optional<ConversionInstallation> publishedInstallation(long storeId, long productId, Instant now) {
        if (storeId <= 0 || productId <= 0 || stores.findByStoreId(storeId).filter(ConversionCampaigns::accessible).isEmpty()) {
            return Optional.empty();
        }
        return installations.findByStoreId(storeId).filter(ConversionInstallation::active)
                .filter(installation -> installation.pilotAccess(now));
    }

    @Transactional
    public void recordEvent(long storeId, long productId, ConversionEvents.Input event) {
        var now = Instant.now();
        publishedInstallation(storeId, productId, now).ifPresent(installation -> {
            var candidates = campaigns.findPublishedByProduct(installation.id(), productId);
            candidates.stream().filter(campaign -> campaign.id() == event.campaignId())
                    .filter(campaign -> eligible(campaign, event.kind(), now)).findFirst()
                    .ifPresent(campaign -> events.record(campaign.id(), event.kind(), event.eventId(), now));
        });
    }

    @Transactional(readOnly = true)
    public Optional<String> bannerLink(long storeId, long productId, long campaignId) {
        var now = Instant.now();
        return publishedInstallation(storeId, productId, now).flatMap(installation ->
                campaigns.findPublishedByProduct(installation.id(), productId).stream()
                        .filter(candidate -> candidate.id() == campaignId)
                        .map(ConversionCampaign::publishedBanner)
                        .filter(java.util.Objects::nonNull)
                        .filter(banner -> banner.activeAt(now))
                        .map(CampaignBanner::linkUrl)
                        .filter(java.util.Objects::nonNull)
                        .filter(CampaignBanner::validLink)
                        .findFirst());
    }

    private static boolean eligible(ConversionCampaign campaign, ConversionEvents.Kind kind, Instant now) {
        var banner = campaign.publishedBanner();
        if (banner != null) {
            return banner.activeAt(now) && switch (kind) {
                case IMPRESSION -> true;
                case CLICK -> banner.linkUrl() != null;
                case CONFIRMED_ADD -> false;
            };
        }
        return campaign.publishedComplementId() != null;
    }

    @Transactional(readOnly = true)
    public ConversionEvents.Counts results(ConversionSession session, long id, Instant from, Instant until) {
        requireOwner(session, false);
        campaign(session, id);
        return events.counts(session.installationId(), id, from, until);
    }

    @Transactional(readOnly = true)
    public ConversionInstallation.PilotPlan pilotPlan(ConversionSession session) {
        requireStore(stores.findByStoreId(session.storeId()));
        return requireInstallation(session).pilotPlan(Instant.now());
    }

    @Transactional
    public void pilotAction(ConversionSession session, ConversionInstallation.PilotAction action) {
        requireStore(stores.findByStoreIdForUpdate(session.storeId()));
        requireInstallation(session).changePilotPlan(action, Instant.now());
    }

    private Owner requireOwner(ConversionSession session, boolean write) {
        // Serialize campaign writes and revocation on the same store row used by store access blocking.
        var store = requireStore(write ? stores.findByStoreIdForUpdate(session.storeId())
                : stores.findByStoreId(session.storeId()));
        return new Owner(store.getStoreName(), store.getStoreCountryCode(), requireInstallation(session).zone());
    }

    private ConversionInstallation requireInstallation(ConversionSession session) {
        return installations.findByStoreId(session.storeId())
                .filter(candidate -> candidate.active() && candidate.id().equals(session.installationId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    private static Store requireStore(Optional<Store> store) {
        return store.filter(ConversionCampaigns::accessible)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    static boolean accessible(Store store) {
        return store.getAccessBlockedAt() == null && !store.isErasurePending();
    }

    private ConversionCampaign campaign(ConversionSession session, long id) {
        return campaigns.findByIdAndInstallationId(id, session.installationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    record Owner(String name, String country, ZoneId zone) {}
    record Panel(Owner owner, List<CampaignView> entries) {}

    record CampaignView(long id, long revision, CampaignCopy draft, Set<Long> products, Long complementId, CampaignBanner banner,
                        boolean enabled, boolean pendingChanges, Instant publishedAt) {
        static CampaignView of(ConversionCampaign campaign) {
            return new CampaignView(campaign.id(), campaign.draftRevision(), campaign.draft(), campaign.draftProducts(), campaign.draftComplementId(), campaign.draftBanner(),
                    campaign.enabled(), campaign.pendingChanges(), campaign.publishedAt());
        }
    }

    record BannerWindow(Instant serverNow, Instant nextStartsAt, PublishedBanner active, String zone) {}

    record PublishedBanner(long id, String title, String message, String background, String foreground,
                           Instant endsAt, String linkUrl, String linkLabel, boolean countdown, String shippingCondition) {
        static PublishedBanner of(ConversionCampaign campaign) {
            var copy = campaign.published();
            var banner = campaign.publishedBanner();
            return new PublishedBanner(campaign.id(), copy.title(), copy.message(), copy.background(), copy.foreground(),
                    banner.endsAt(), banner.linkUrl(), banner.linkLabel(), Boolean.TRUE.equals(banner.countdown()),
                    banner.shippingCondition());
        }
    }

    record PublishedOffers(List<PublishedCampaign> campaigns, Instant accessUntil) {}

    public record PublishedCampaign(long id, String title, String message, String background, String foreground, Long complementId) {
        static PublishedCampaign of(ConversionCampaign campaign) {
            var copy = campaign.published();
            return new PublishedCampaign(campaign.id(), copy.title(), copy.message(), copy.background(), copy.foreground(),
                    campaign.publishedComplementId());
        }
    }
}
