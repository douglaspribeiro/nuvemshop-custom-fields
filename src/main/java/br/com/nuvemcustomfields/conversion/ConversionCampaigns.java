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
    private final ConversionAccess access;

    ConversionCampaigns(StoreRepository stores, ConversionInstallationRepository installations,
                        ConversionCampaignRepository campaigns, ConversionEvents events,
                        ConversionAccess access) {
        this.stores = stores;
        this.installations = installations;
        this.campaigns = campaigns;
        this.events = events;
        this.access = access;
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
        var installation = requireInstallation(session);
        requireStore(stores.findByStoreIdForUpdate(session.storeId()), installation);
        if (!installation.pilotAccess(Instant.now(), access.freePreviewAllowed(session.storeId()))) {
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
        // Revocation stays available even after the flag/allowlist is turned off.
        stores.findByStoreIdForUpdate(session.storeId());
        installations.findByStoreId(session.storeId())
                .filter(installation -> installation.id().equals(session.installationId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN))
                .revoke(Instant.now());
    }

    /** app/uninstalled webhook: revoking the installation cuts panel and public reads at once. */
    @Transactional
    public void uninstall(long storeId) {
        stores.findByStoreIdForUpdate(storeId);
        installations.findByStoreId(storeId).ifPresent(installation -> installation.revoke(Instant.now()));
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
        if (storeId <= 0 || productId <= 0 || !access.enabled(storeId)) {
            return Optional.empty();
        }
        var installation = installations.findByStoreId(storeId).filter(ConversionInstallation::active)
                .filter(candidate -> candidate.pilotAccess(now, access.freePreviewAllowed(storeId)))
                .orElse(null);
        if (installation == null) return Optional.empty();
        return stores.findByStoreId(storeId).filter(store -> accessible(store, installation))
                .map(store -> installation);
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
        var installation = requireInstallation(session);
        requireStore(stores.findByStoreId(session.storeId()), installation);
        return installation.pilotPlan(Instant.now(), access.freePreviewAllowed(session.storeId()));
    }

    @Transactional
    public void pilotAction(ConversionSession session, ConversionInstallation.PilotAction action) {
        // The simulated pilot plan is a homologation tool. A real store only gains a paid
        // period through billing, which is not wired yet, so no action here grants access.
        if (!access.fixtureEnabled(session.storeId())) {
            throw new CampaignCopy.Invalid("conversion.pilot.accessEnded");
        }
        var installation = requireInstallation(session);
        requireStore(stores.findByStoreIdForUpdate(session.storeId()), installation);
        installation.changePilotPlan(action, Instant.now());
    }

    Owner requireOwner(ConversionSession session, boolean write) {
        access.requireEnabled(session.storeId());
        var installation = requireInstallation(session);
        // Serialize campaign writes and revocation on the same store row used by store access blocking.
        var store = requireStore(write ? stores.findByStoreIdForUpdate(session.storeId())
                : stores.findByStoreId(session.storeId()), installation);
        return new Owner(store.getStoreName(), store.getStoreCountryCode(), installation.zone());
    }

    private ConversionInstallation requireInstallation(ConversionSession session) {
        return installations.findByStoreId(session.storeId())
                .filter(candidate -> candidate.active() && candidate.id().equals(session.installationId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    private Store requireStore(Optional<Store> store, ConversionInstallation installation) {
        return store.filter(candidate -> accessible(candidate, installation))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    /**
     * The Vitrine is a separate Partner app: a real store only serves while its own
     * installation credential is present (revoked by its own app/uninstalled webhook),
     * regardless of the main app's state. The fictional homologation identity is exempt.
     */
    boolean accessible(Store store, ConversionInstallation installation) {
        if (store.getAccessBlockedAt() != null || store.isErasurePending()) return false;
        return access.fixtureEnabled(store.getStoreId())
                || (installation != null && installation.hasOwnCredential());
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
