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

    ConversionCampaigns(StoreRepository stores, ConversionInstallationRepository installations,
                        ConversionCampaignRepository campaigns) {
        this.stores = stores;
        this.installations = installations;
        this.campaigns = campaigns;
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
    public void save(ConversionSession session, Long id, long revision, CampaignCopy copy, Set<Long> products, Long complementId) {
        requireOwner(session, true);
        if (products.isEmpty() || products.size() > 100 || products.stream().anyMatch(product -> product <= 0)) {
            throw new CampaignCopy.Invalid("conversion.error.products");
        }
        if (complementId != null && (complementId <= 0 || products.contains(complementId))) {
            throw new CampaignCopy.Invalid("conversion.error.complement");
        }
        if (id == null) {
            campaigns.save(new ConversionCampaign(session.installationId(), copy, products, complementId));
        } else {
            campaign(session, id).edit(revision, copy, products, complementId);
        }
    }

    @Transactional
    public void publish(ConversionSession session, long id, long revision) {
        requireOwner(session, true);
        campaign(session, id).publish(revision, Instant.now());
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
        if (storeId <= 0 || productId <= 0 || stores.findByStoreId(storeId).filter(ConversionCampaigns::accessible).isEmpty()) {
            return List.of();
        }
        return installations.findByStoreId(storeId).filter(ConversionInstallation::active)
                .map(installation -> campaigns.findPublishedByProduct(installation.id(), productId)
                        .stream().map(PublishedCampaign::of).toList())
                .orElseGet(List::of);
    }

    private Owner requireOwner(ConversionSession session, boolean write) {
        // Serialize campaign writes and revocation on the same store row used by store access blocking.
        var store = requireStore(write ? stores.findByStoreIdForUpdate(session.storeId())
                : stores.findByStoreId(session.storeId()));
        var installation = installations.findByStoreId(session.storeId())
                .filter(candidate -> candidate.active() && candidate.id().equals(session.installationId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        return new Owner(store.getStoreName(), store.getStoreCountryCode(), installation.zone());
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

    record CampaignView(long id, long revision, CampaignCopy draft, Set<Long> products, Long complementId,
                        boolean enabled, boolean pendingChanges, Instant publishedAt) {
        static CampaignView of(ConversionCampaign campaign) {
            return new CampaignView(campaign.id(), campaign.draftRevision(), campaign.draft(), campaign.draftProducts(), campaign.draftComplementId(),
                    campaign.enabled(), campaign.pendingChanges(), campaign.publishedAt());
        }
    }

    public record PublishedCampaign(long id, String title, String message, String background, String foreground, Long complementId) {
        static PublishedCampaign of(ConversionCampaign campaign) {
            var copy = campaign.published();
            return new PublishedCampaign(campaign.id(), copy.title(), copy.message(), copy.background(), copy.foreground(),
                    campaign.publishedComplementId());
        }
    }
}
