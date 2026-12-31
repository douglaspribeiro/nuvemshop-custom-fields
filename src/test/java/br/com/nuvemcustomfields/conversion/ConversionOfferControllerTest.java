package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.complements.ComplementStorefrontController;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class ConversionOfferControllerTest {
    private static final long STORE = ConversionFixture.BR.storeId;
    private static final long PARENT = 900001;
    private final ConversionCampaigns campaigns = mock(ConversionCampaigns.class);
    private final ComplementStorefrontController complements = mock(ComplementStorefrontController.class);
    private final ConversionOfferController controller = new ConversionOfferController(campaigns, complements, ConversionTestAccess.enabled(), ConversionTestAccess.fixtureCatalog());

    @Test
    void savesPublishesAndRemovesTheComplementIndependentlyOfTheCopy() {
        var copy = CampaignCopy.from("Título", "Mensagem", "#ffffff", "#111111");
        var campaign = new ConversionCampaign("installation", copy, Set.of(PARENT), 900002L);
        assertThat(campaign.publishedComplementId()).isNull();

        campaign.publish(1, Instant.EPOCH);
        campaign.edit(1, copy, Set.of(PARENT), null);
        assertThat(campaign.pendingChanges()).isTrue();
        assertThat(campaign.draftComplementId()).isNull();
        assertThat(campaign.publishedComplementId()).isEqualTo(900002L);

        campaign.publish(2, Instant.EPOCH.plusSeconds(1));
        assertThat(campaign.publishedComplementId()).isNull();
        assertThat(campaign.pendingChanges()).isFalse();
    }

    @Test
    void suppressesUnavailableUnknownSelfLinkedAndDuplicateOffers() {
        published(List.of(campaign(1, 900003), campaign(2, 900004),
                campaign(3, PARENT), campaign(4, 900002), campaign(5, 900002)), null);
        catalogs(List.of(), List.of());

        var response = controller.offers(STORE, PARENT);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).singleElement().satisfies(offer -> {
            assertThat(offer.campaignId()).isEqualTo(4);
            assertThat(offer.productId()).isEqualTo(900002);
            assertThat(offer.currency()).isEqualTo("BRL");
            assertThat(offer.chooseVariant()).isTrue();
            assertThat(offer.variants()).extracting(ConversionFixture.Variant::name).containsExactly("P", "M");
            assertThat(offer.variants()).extracting(ConversionFixture.Variant::price).containsExactly("29.90", "32.90");
        });
    }

    @Test
    void eachComplementsSurfaceTakesPrecedenceForTheSameProductPair() {
        var duplicate = new ComplementStorefrontController.Item(900002, 1, "Original", null, "1",
                null, 1, null, false, null);
        published(List.of(campaign(1, 900002)), null);

        catalogs(List.of(duplicate), List.of());
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
        catalogs(List.of(), List.of(duplicate));
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
    }

    @Test
    void noCatalogAccessWhenTheInstallationOrPublishedOfferIsMissing() {
        when(campaigns.publishedOffers(123, PARENT))
                .thenReturn(new ConversionCampaigns.PublishedOffers(List.of(), null));
        assertThat(controller.offers(123, PARENT).getBody()).isEmpty();
        published(List.of(), null);
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
        verifyNoInteractions(complements);
    }

    @Test
    void hidesTheWidgetWhenEligibilityCannotBeRead() {
        when(campaigns.publishedOffers(STORE, PARENT)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThat(controller.offers(STORE, PARENT).getStatusCode().value()).isEqualTo(503);
        verifyNoInteractions(complements);
    }

    @Test
    void exposesTimeLeftForAnActivePeriodAndNeverReturnsAnExpiredComplement() {
        catalogs(List.of(), List.of());
        published(List.of(campaign(1, 900002)), Instant.now().plusSeconds(60));
        var response = controller.offers(STORE, PARENT);
        assertThat(response.getBody()).hasSize(1);
        assertThat(Long.parseLong(response.getHeaders().getFirst(ConversionOfferController.ACCESS_REMAINING)))
                .isPositive().isLessThanOrEqualTo(60_000);

        published(List.of(campaign(1, 900002)), Instant.now().minusSeconds(1));
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
    }

    private void published(List<ConversionCampaigns.PublishedCampaign> offers, Instant accessUntil) {
        when(campaigns.publishedOffers(STORE, PARENT))
                .thenReturn(new ConversionCampaigns.PublishedOffers(offers, accessUntil));
    }

    private void catalogs(List<ComplementStorefrontController.Item> integrated,
                          List<ComplementStorefrontController.Item> standalone) {
        when(complements.get(STORE, PARENT))
                .thenReturn(new ComplementStorefrontController.Catalog("pt-BR", "BRL", integrated));
        when(complements.standalone(STORE, PARENT))
                .thenReturn(new ComplementStorefrontController.Catalog("pt-BR", "BRL", standalone));
    }

    private static ConversionCampaigns.PublishedCampaign campaign(long id, long complement) {
        return new ConversionCampaigns.PublishedCampaign(id, "Oferta", "Mensagem", "#ffffff", "#111111", complement);
    }
}
