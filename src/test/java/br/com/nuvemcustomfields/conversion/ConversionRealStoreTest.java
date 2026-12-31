package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class ConversionRealStoreTest {
    private static ConversionProperties properties(boolean enabled, boolean freePreview) {
        return new ConversionProperties(enabled, null, null, null,
                new ConversionProperties.Pilot(freePreview, null),
                new ConversionProperties.Telemetry(2, 3, 180),
                new ConversionProperties.Catalog(50));
    }

    private static ConversionAccess access(boolean enabled, boolean freePreview, String grants) {
        return new ConversionAccess(properties(enabled, freePreview),
                new FeatureAccessProperties(grants), new MockEnvironment());
    }

    @Test
    void flagAndAllowlistAreBothRequiredAndFailClosed() {
        assertThat(access(false, false, "123:conversion-showcase").enabled(123)).isFalse();
        assertThat(access(true, false, "").enabled(123)).isFalse();
        assertThat(access(true, false, "456:conversion-showcase").enabled(123)).isFalse();
        assertThat(access(true, false, "lixo,123:conversion-showcase").enabled(123)).isFalse();
        assertThat(access(true, false, "123:conversion-showcase").enabled(123)).isTrue();
        // Fixture stores never open outside local homologation.
        assertThat(access(true, true, "").enabled(ConversionFixture.BR.storeId)).isFalse();
    }

    @Test
    void freePreviewOnlyInsideTheClosedPilot() {
        assertThat(access(true, false, "123:conversion-showcase").freePreviewAllowed(123)).isFalse();
        assertThat(access(true, true, "123:conversion-showcase").freePreviewAllowed(123)).isTrue();
        assertThat(access(true, true, "").freePreviewAllowed(123)).isFalse();
        var installation = new ConversionInstallation(123, ZoneId.of("America/Sao_Paulo"));
        assertThat(installation.pilotAccess(Instant.now())).isFalse();
    }

    @Test
    void publicEndpointsAnswer404WhileDisabled() {
        var campaigns = mock(ConversionCampaigns.class);
        var disabled = ConversionTestAccess.disabled();
        var offers = new ConversionOfferController(campaigns, mock(
                br.com.nuvemcustomfields.complements.ComplementStorefrontController.class),
                disabled, mock(ConversionCatalog.class));
        assertThat(offers.offers(123, 42).getStatusCode().value()).isEqualTo(404);
        var banner = new ConversionPublicController(campaigns, disabled);
        assertThat(banner.banner(123, 42).getStatusCode().value()).isEqualTo(404);
        assertThat(banner.published(123, 42).getStatusCode().value()).isEqualTo(404);
        var telemetry = new ConversionTelemetryController(campaigns, mock(ConversionEvents.class),
                disabled, ConversionTestAccess.limiter());
        assertThat(telemetry.event(123, 42,
                new ConversionEvents.Input(1, ConversionEvents.Kind.IMPRESSION, java.util.UUID.randomUUID()),
                new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(404);
        verifyNoInteractions(campaigns);
    }

    @Test
    void resolvesRealOfferWithPromotionalPriceUnmanagedStockAndHttpsOnlyAssets() throws Exception {
        var store = new Store();
        store.setStoreId(123L);
        store.setStoreCountryCode("BR");
        var product = new ObjectMapper().readTree("""
                {"id":42,"name":{"pt":"Caneca"},"visibility":"visible",
                 "canonical_url":"https://loja.example/produtos/caneca?x=1",
                 "images":[{"src":"http://cdn.example/a.jpg","position":1},
                           {"src":"https://cdn.example/b.jpg","position":2}],
                 "variants":[
                   {"id":7,"product_id":42,"price":"50.00","promotional_price":"39.90",
                    "stock_management":false,"stock":null,"values":[{"pt":"Azul"}]},
                   {"id":8,"product_id":42,"price":"50.00","promotional_price":"",
                    "stock_management":true,"stock":0,"values":[{"pt":"Verde"}]},
                   {"id":9,"product_id":99,"price":"10.00","values":[]}]}
                """);
        var offer = ConversionCatalog.toOffer(store, product);
        assertThat(offer).isNotNull();
        assertThat(offer.name()).isEqualTo("Caneca");
        assertThat(offer.image()).isEqualTo("https://cdn.example/b.jpg");
        assertThat(offer.productPath()).isEqualTo("/produtos/caneca?x=1");
        assertThat(offer.variants()).hasSize(2);
        assertThat(offer.variants().getFirst().price()).isEqualTo("39.90");
        assertThat(offer.variants().getFirst().stock()).isNull();
        assertThat(offer.variants().getFirst().inStock()).isTrue();
        assertThat(offer.variants().get(1).inStock()).isFalse();
        assertThat(offer.available()).isTrue();
    }

    @Test
    void hiddenOrUnpublishedProductsAndForeignCanonicalUrlsDoNotResolve() throws Exception {
        var store = new Store();
        store.setStoreId(123L);
        var mapper = new ObjectMapper();
        assertThat(ConversionCatalog.toOffer(store, mapper.readTree(
                "{\"id\":42,\"visibility\":\"hidden\",\"variants\":[{\"id\":7,\"price\":\"10\"}]}"))).isNull();
        assertThat(ConversionCatalog.toOffer(store, mapper.readTree(
                "{\"id\":42,\"published\":false,\"variants\":[{\"id\":7,\"price\":\"10\"}]}"))).isNull();
        assertThat(ConversionCatalog.httpsPath("http://loja.example/produtos/x")).isNull();
        assertThat(ConversionCatalog.httpsPath("https://user@loja.example/produtos/x")).isNull();
        assertThat(ConversionCatalog.httpsPath("javascript:alert(1)")).isNull();
    }

    @Test
    void telemetryLimiterCapsPerIpAndPerStore() {
        var limiter = new ConversionTelemetryLimiter(access(true, false, "123:conversion-showcase"));
        assertThat(limiter.tryAcquire(123, "10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(123, "10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(123, "10.0.0.1")).isFalse();
        assertThat(limiter.tryAcquire(123, "10.0.0.2")).isTrue();
        assertThat(limiter.tryAcquire(123, "10.0.0.3")).isFalse();
    }

    @Test
    void retentionPurgesOnlyWhenEnabledWithPositiveRetention() {
        var events = mock(ConversionEvents.class);
        when(events.purgeOlderThan(any(), anyInt())).thenReturn(10);
        var job = new ConversionRetentionJob(access(true, false, "123:conversion-showcase"), events);
        assertThat(job.purge(Instant.parse("2026-12-31T00:00:00Z"))).isEqualTo(10);
        verify(events).purgeOlderThan(Instant.parse("2026-07-04T00:00:00Z"), 5_000);

        var disabledJob = new ConversionRetentionJob(
                new ConversionAccess(ConversionProperties.disabled(),
                        new FeatureAccessProperties(""), new MockEnvironment()), events);
        assertThat(disabledJob.purge(Instant.now())).isZero();
        verifyNoMoreInteractions(events);
    }

    @Test
    void uninstallRevokesInstallationAndDropsCredential() {
        var stores = mock(StoreRepository.class);
        var installations = mock(ConversionInstallationRepository.class);
        var installation = new ConversionInstallation(123, ZoneId.of("America/Sao_Paulo"));
        installation.install("token", "read_products", ZoneId.of("America/Sao_Paulo"));
        when(installations.findByStoreId(123)).thenReturn(Optional.of(installation));
        var campaigns = new ConversionCampaigns(stores, installations,
                mock(ConversionCampaignRepository.class), mock(ConversionEvents.class),
                access(true, false, "123:conversion-showcase"));
        campaigns.uninstall(123);
        assertThat(installation.active()).isFalse();
        assertThat(installation.hasOwnCredential()).isFalse();
        // A revoked installation serves nothing even with the flag and allowlist on.
        var store = new Store();
        store.setStoreId(123L);
        when(stores.findByStoreId(123L)).thenReturn(Optional.of(store));
        assertThat(campaigns.published(123, 42)).isEmpty();
    }

    @Test
    void uninstalledMainAppStoreStopsServingUnlessOwnCredentialExists() {
        var campaigns = new ConversionCampaigns(mock(StoreRepository.class),
                mock(ConversionInstallationRepository.class), mock(ConversionCampaignRepository.class),
                mock(ConversionEvents.class), access(true, false, "123:conversion-showcase"));
        var store = new Store();
        store.setStoreId(123L);
        store.setUninstalledAt(Instant.now());
        var sameApp = new ConversionInstallation(123, ZoneId.of("America/Sao_Paulo"));
        assertThat(campaigns.accessible(store, sameApp)).isFalse();
        var separateApp = new ConversionInstallation(123, ZoneId.of("America/Sao_Paulo"));
        separateApp.install("token", "read_products", ZoneId.of("America/Sao_Paulo"));
        assertThat(campaigns.accessible(store, separateApp)).isTrue();
    }

    @Test
    void scriptAssociationIsInertUntilConfigured() {
        var api = mock(NuvemshopApiClient.class);
        var nuvemshop = new NuvemshopProperties("1", "secret", "https://app.example/cb",
                "https://example/{clientId}", "https://example/token", "https://api.example",
                "https://app.example", "read_products", "agent", null, null, null);
        var store = new Store();
        store.setStoreId(123L);
        var off = new ConversionScriptInstaller(access(true, false, "123:conversion-showcase"), api, nuvemshop);
        assertThat(off.configured()).isFalse();
        assertThat(off.associate(store)).isFalse();
        verifyNoInteractions(api);

        var configured = new ConversionAccess(
                new ConversionProperties(true, null, "777", null, null, null, null),
                new FeatureAccessProperties("123:conversion-showcase"), new MockEnvironment());
        when(api.listScripts(store)).thenReturn(new ObjectMapper().createArrayNode());
        var on = new ConversionScriptInstaller(configured, api, nuvemshop);
        assertThat(on.associate(store)).isTrue();
        assertThat(on.associate(store)).isTrue();
        verify(api, times(1)).createScript(store, 777L);
    }

    @Test
    void oauthInstallIs404UntilSeparateCredentialsExist() {
        var installations = new ConversionInstallations(access(true, false, "123:conversion-showcase"),
                mock(StoreRepository.class), mock(ConversionInstallationRepository.class),
                mock(ConversionCampaigns.class), mock(ConversionCatalog.class),
                mock(ConversionScriptInstaller.class), mock(NuvemshopApiClient.class),
                new NuvemshopProperties("1", "secret", "https://app.example/cb",
                        "https://example/{clientId}", "https://example/token", "https://api.example",
                        "https://app.example", "read_products", "agent", null, null, null),
                org.springframework.web.client.RestClient.builder());
        assertThat(installations.oauthEnabled()).isFalse();
        assertThatThrownBy(() -> installations.install("code"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
        assertThat(installations.panelVisible(123)).isTrue();
        assertThat(installations.panelVisible(456)).isFalse();
        assertThat(installations.authorizationUrl()).isEmpty();
        // Not installed and OAuth not configured: dashboard entry stays 404.
        assertThatThrownBy(() -> installations.enterFromDashboard(123))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
        assertThat(List.of()).isEmpty();
    }

    @Test
    void dashboardEntryRedirectsToPartnerAuthorizationUntilInstalled() {
        var repository = mock(ConversionInstallationRepository.class);
        when(repository.findByStoreId(123)).thenReturn(Optional.empty());
        var oauth = new ConversionProperties(true,
                new ConversionProperties.OAuth("999", "secret", "read_products"), null, null, null, null, null);
        var installations = new ConversionInstallations(
                new ConversionAccess(oauth, new FeatureAccessProperties("123:conversion-showcase"),
                        new MockEnvironment()),
                mock(StoreRepository.class), repository, mock(ConversionCampaigns.class),
                mock(ConversionCatalog.class), mock(ConversionScriptInstaller.class),
                mock(NuvemshopApiClient.class),
                new NuvemshopProperties("1", "secret", "https://app.example/cb",
                        "https://www.nuvemshop.com.br/apps/{clientId}/authorize", "https://example/token",
                        "https://api.example", "https://app.example", "read_products", "agent",
                        null, null, null),
                org.springframework.web.client.RestClient.builder());
        assertThat(installations.oauthEnabled()).isTrue();
        assertThat(installations.authorizationUrl())
                .contains("https://www.nuvemshop.com.br/apps/999/authorize");
        assertThat(installations.enterFromDashboard(123)).isEmpty();

        var installed = new ConversionInstallation(123, ZoneId.of("America/Sao_Paulo"));
        installed.install("token", "read_products", ZoneId.of("America/Sao_Paulo"));
        when(repository.findByStoreId(123)).thenReturn(Optional.of(installed));
        assertThat(installations.enterFromDashboard(123)).contains(installed);
    }
}
