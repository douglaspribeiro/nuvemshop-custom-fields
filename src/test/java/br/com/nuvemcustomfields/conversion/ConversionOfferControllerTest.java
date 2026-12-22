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
    private final ConversionOfferController controller = new ConversionOfferController(campaigns, complements);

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
        when(campaigns.published(STORE, PARENT)).thenReturn(List.of(campaign(1, 900003), campaign(2, 900004),
                campaign(3, PARENT), campaign(4, 900002), campaign(5, 900002)));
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
        when(campaigns.published(STORE, PARENT)).thenReturn(List.of(campaign(1, 900002)));

        catalogs(List.of(duplicate), List.of());
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
        catalogs(List.of(), List.of(duplicate));
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
    }

    @Test
    void noCatalogAccessWhenTheInstallationOrPublishedOfferIsMissing() {
        assertThat(controller.offers(123, PARENT).getBody()).isEmpty();
        verifyNoInteractions(campaigns);
        when(campaigns.published(STORE, PARENT)).thenReturn(List.of());
        assertThat(controller.offers(STORE, PARENT).getBody()).isEmpty();
        verifyNoInteractions(complements);
    }

    @Test
    void hidesTheWidgetWhenEligibilityCannotBeRead() {
        when(campaigns.published(STORE, PARENT)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThat(controller.offers(STORE, PARENT).getStatusCode().value()).isEqualTo(503);
        verifyNoInteractions(complements);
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
