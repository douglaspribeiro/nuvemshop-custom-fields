package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ConversionCampaignsTest {
    private final StoreRepository stores = mock(StoreRepository.class);
    private final ConversionInstallationRepository installations = mock(ConversionInstallationRepository.class);
    private final ConversionCampaignRepository repository = mock(ConversionCampaignRepository.class);
    private final ConversionEvents events = mock(ConversionEvents.class);
    private final ConversionCampaigns campaigns = new ConversionCampaigns(stores, installations, repository, events, ConversionTestAccess.enabled());
    private final ConversionInstallation own = new ConversionInstallation(10, ZoneId.of("America/Sao_Paulo"));
    private final ConversionInstallation other = new ConversionInstallation(20, ZoneId.of("America/Argentina/Buenos_Aires"));
    private final ConversionSession session = new ConversionSession(10, own.id(), "token");

    @BeforeEach
    void storesAndInstallations() {
        stubStore(10);
        stubStore(20);
        when(installations.findByStoreId(10)).thenReturn(Optional.of(own));
        when(installations.findByStoreId(20)).thenReturn(Optional.of(other));
    }

    @Test
    void listAndMutationsAreScopedToTheInstallationIdFromTheSession() {
        assertThat(campaigns.list(session).entries()).isEmpty();
        verify(repository).findAllByInstallationIdOrderByIdDesc(own.id());
        assertThatThrownBy(() -> campaigns.pause(session, 51))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
        verify(repository).findByIdAndInstallationId(51, own.id());
        verify(repository, never()).findByIdAndInstallationId(51, other.id());
        assertForbidden(() -> campaigns.list(new ConversionSession(10, other.id(), "token")));
    }

    @Test
    void revocationRemovesPanelAndPublicAccessWithoutReadingCampaignRows() {
        campaigns.revoke(session);
        campaigns.revoke(session);
        assertForbidden(() -> campaigns.list(session));
        assertForbidden(() -> campaigns.publish(session, 51, 1));
        assertThat(campaigns.published(10, 42)).isEmpty();
        verifyNoInteractions(repository);
    }

    @Test
    void permanentStoreBlockPreventsBothReadsEvenWithAnActiveInstallation() {
        stores.findByStoreId(10L).orElseThrow().setAccessBlockedAt(Instant.now());
        assertForbidden(() -> campaigns.list(session));
        assertThat(campaigns.published(10, 42)).isEmpty();
        verifyNoInteractions(repository);
    }

    @Test
    void storefrontReadsThePublishedSnapshotOnlyForTheRequestedStoreAndProduct() {
        var draft = CampaignCopy.from("Oferta publicada", "Texto publicado", "#FFFFFF", "#111111");
        var campaign = spy(new ConversionCampaign(own.id(), draft, Set.of(42L)));
        when(campaign.id()).thenReturn(51L);
        assertThat(campaigns.published(10, 42)).isEmpty();

        campaign.publish(1, Instant.now());
        campaign.edit(1, CampaignCopy.from("Rascunho privado", "Texto privado", "#FFFFFF", "#111111"), Set.of(43L));
        when(repository.findPublishedByProduct(own.id(), 42)).thenReturn(List.of(campaign));

        var publicController = new ConversionPublicController(campaigns, ConversionTestAccess.enabled());
        var response = publicController.published(10, 42);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).containsExactly(
                new ConversionCampaigns.PublishedCampaign(51L, "Oferta publicada", "Texto publicado", "#ffffff", "#111111", null));
        assertThat(campaigns.published(10, 43)).isEmpty();
        assertThat(campaigns.published(20, 42)).isEmpty();
        verify(repository).findPublishedByProduct(other.id(), 42);
    }

    @Test
    void rejectsAnEmptyAudienceBeforeSaving() {
        var copy = CampaignCopy.from("Campanha", "Texto", "#ffffff", "#000000");
        assertThatThrownBy(() -> campaigns.save(session, null, 0, copy, Set.of(), null, null))
                .hasMessage("conversion.error.products");
        verifyNoInteractions(repository);
    }

    @Test
    void picksThePublishedBannerOnlyDuringItsWindowAndKeepsDraftEditsPrivate() {
        var copy = CampaignCopy.from("Faixa", "Mensagem", "#ffffff", "#000000");
        var starts = Instant.parse("2030-01-01T12:00:00Z");
        var ends = starts.plusSeconds(60);
        var banner = new CampaignBanner(starts, ends, null, null, true, "Somente nesta região");
        var campaign = spy(new ConversionCampaign(own.id(), copy, Set.of(42L), null, banner));
        when(campaign.id()).thenReturn(51L);
        assertThat(campaigns.banner(10, 42, starts).active()).isNull();

        campaign.publish(1, starts.minusSeconds(100));
        campaign.edit(1, copy, Set.of(43L), null, null);
        when(repository.findPublishedByProduct(own.id(), 42)).thenReturn(List.of(campaign));

        assertThat(campaigns.banner(10, 42, starts.minusMillis(1)))
                .satisfies(window -> {
                    assertThat(window.active()).isNull();
                    assertThat(window.nextStartsAt()).isEqualTo(starts);
                });
        assertThat(campaigns.banner(10, 42, starts).active().shippingCondition()).isEqualTo("Somente nesta região");
        assertThat(campaigns.banner(10, 42, ends.minusMillis(1)).active().id()).isEqualTo(51L);
        assertThat(campaigns.banner(10, 42, ends).active()).isNull();
        assertThat(campaigns.banner(10, 43, starts).active()).isNull();
        assertThat(campaigns.banner(20, 42, starts).active()).isNull();
        assertThat(campaigns.published(10, 42)).isEmpty();
        assertThat(campaign.pendingChanges()).isTrue();

        campaign.pause();
        when(repository.findPublishedByProduct(own.id(), 42)).thenReturn(List.of());
        assertThat(campaigns.banner(10, 42, starts).active()).isNull();
    }

    @Test
    void rejectsOverlappingPublishedBannersForTheSameAudience() {
        var copy = CampaignCopy.from("Faixa", "Mensagem", "#ffffff", "#000000");
        var start = Instant.now().plusSeconds(60);
        var end = start.plusSeconds(60);
        var draft = new ConversionCampaign(own.id(), copy, Set.of(42L), null,
                new CampaignBanner(start, end, null, null, false, null));
        when(repository.findByIdAndInstallationId(51, own.id())).thenReturn(Optional.of(draft));
        when(repository.findOverlappingBanners(own.id(), 51, Set.of(42L), start, end)).thenReturn(List.of(draft));
        assertThatThrownBy(() -> campaigns.publish(session, 51, 1)).hasMessage("conversion.error.banner.duplicate");
        assertThat(draft.enabled()).isFalse();

        when(repository.findOverlappingBanners(own.id(), 51, Set.of(42L), start, end)).thenReturn(List.of());
        campaigns.publish(session, 51, 1);
        assertThat(draft.enabled()).isTrue();
    }

    @Test
    void acceptsConfirmedAdditionOnlyFromThePublishedComplementOnTheCurrentProduct() {
        var copy = CampaignCopy.from("Oferta", "Complemento", "#ffffff", "#000000");
        var candidate = spy(new ConversionCampaign(own.id(), copy, Set.of(42L), 43L));
        when(candidate.id()).thenReturn(51L);
        candidate.publish(1, Instant.now());
        when(repository.findPublishedByProduct(own.id(), 42)).thenReturn(List.of(candidate));
        var input = new ConversionEvents.Input(51L, ConversionEvents.Kind.CONFIRMED_ADD, UUID.randomUUID());

        campaigns.recordEvent(20, 42, input);
        campaigns.recordEvent(10, 43, input);
        verifyNoInteractions(events);

        campaigns.recordEvent(10, 42, input);
        verify(events).record(eq(51L), eq(input.kind()), eq(input.eventId()), any(Instant.class));
    }

    @Test
    void rejectsConfirmedAddsForBannersAndKeepsReportScopedToInstallation() {
        var copy = CampaignCopy.from("Faixa", "Mensagem", "#ffffff", "#000000");
        var now = Instant.now();
        var banner = new CampaignBanner(now.minusSeconds(30), now.plusSeconds(30), null, null, false, null);
        var candidate = spy(new ConversionCampaign(own.id(), copy, Set.of(42L), null, banner));
        when(candidate.id()).thenReturn(51L);
        candidate.publish(1, now);
        when(repository.findPublishedByProduct(own.id(), 42)).thenReturn(List.of(candidate));
        campaigns.recordEvent(10, 42, new ConversionEvents.Input(51L, ConversionEvents.Kind.CONFIRMED_ADD, UUID.randomUUID()));
        assertThatThrownBy(() -> campaigns.results(session, 51L, now.minusSeconds(300), now))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(events);

        when(repository.findByIdAndInstallationId(51L, own.id())).thenReturn(Optional.of(candidate));
        when(events.counts(own.id(), 51L, now.minusSeconds(300), now)).thenReturn(new ConversionEvents.Counts(3, 1, 0));
        assertThat(campaigns.results(session, 51L, now.minusSeconds(300), now))
                .isEqualTo(new ConversionEvents.Counts(3, 1, 0));
    }

    @Test
    void pendingPilotPlanDisablesPublishedSurfaceButKeepsOwnerPanelAvailable() {
        campaigns.pilotAction(session, ConversionInstallation.PilotAction.REQUEST);
        assertThat(campaigns.pilotPlan(session).phase()).isEqualTo(ConversionInstallation.PilotPhase.PENDING);
        assertThat(campaigns.published(10, 42)).isEmpty();
        verify(repository, never()).findPublishedByProduct(anyString(), anyLong());

        campaigns.pilotAction(session, ConversionInstallation.PilotAction.CONFIRM);
        assertThat(campaigns.pilotPlan(session).phase()).isEqualTo(ConversionInstallation.PilotPhase.ACTIVE);
        campaigns.published(10, 42);
        verify(repository).findPublishedByProduct(own.id(), 42);
    }

    private void stubStore(long id) {
        var store = new Store();
        store.setStoreId(id);
        store.setUninstalledAt(Instant.now());
        when(stores.findByStoreId(id)).thenReturn(Optional.of(store));
        when(stores.findByStoreIdForUpdate(id)).thenReturn(Optional.of(store));
    }

    private static void assertForbidden(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode().value()).isEqualTo(403));
    }
}
