package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScriptInstallServiceTest {

    private final NuvemshopApiClient apiClient = mock(NuvemshopApiClient.class);
    private final IntegrationLogService integrationLogService = mock(IntegrationLogService.class);

    /**
     * Regressao: um script_id obsoleto (removido no Partner Portal) fazia o createScript
     * lancar e abortar o laco, deixando os scripts seguintes sem instalar.
     */
    @Test
    void recordsHttpStatusAndLastFailureEvenOnFirstAttempt() {
        Store store = store();
        when(apiClient.listScripts(store)).thenReturn(new ObjectMapper().createArrayNode());
        doThrow(org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.NOT_FOUND, "Not Found",
                org.springframework.http.HttpHeaders.EMPTY, new byte[0], null))
                .when(apiClient).createScript(store, 7100L);
        var service = new ScriptInstallService(apiClient, properties("7100", "", ""), integrationLogService);
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        service.registerMetrics(registry);
        service.installPersonalizerScript(store);
        org.junit.jupiter.api.Assertions.assertEquals(1.0, registry.get("ncf.scripts.install.failures")
                .tags("operation", "associate", "status", "404").counter().count());
        org.junit.jupiter.api.Assertions.assertTrue(registry.get("ncf.scripts.install.last.failure.timestamp.seconds")
                .gauge().value() > 0);
    }

    @Test
    void keepsInstallingRemainingScriptsWhenOneScriptIdIsStale() {
        Store store = store();
        when(apiClient.listScripts(store)).thenReturn(new ObjectMapper().createArrayNode());
        doThrow(new IllegalStateException("404 Not Found"))
                .when(apiClient).createScript(store, 7100L);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        service.installPersonalizerScript(store);

        verify(apiClient).createScript(store, 7100L);
        // legado obsoleto e o primeiro do laco; checkout e storefront precisam entrar mesmo assim
        verify(apiClient).createScript(store, 7200L);
        verify(apiClient).createScript(store, 7500L);
        verify(integrationLogService).warn(eq(123L), eq("script.install.script_failed"), anyString());
    }

    @Test
    void installsStorefrontAndCheckoutScriptsWhenBothIdsAreConfigured() {
        Store store = store();
        when(apiClient.listScripts(store)).thenReturn(new ObjectMapper().createArrayNode());

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        service.installPersonalizerScript(store);

        verify(apiClient).createScript(store, 7100L);
        verify(apiClient).createScript(store, 7200L);
        verify(apiClient).createScript(store, 7500L);
    }

    @Test
    void doesNotReinstallScriptAlreadyAssociatedToTheStore() {
        Store store = store();
        ArrayNode scripts = new ObjectMapper().createArrayNode();
        scripts.addObject().put("id", 7100L).put("src", "https://cdn/legacy.js");
        when(apiClient.listScripts(store)).thenReturn(scripts);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        service.installPersonalizerScript(store);

        verify(apiClient, never()).createScript(store, 7100L);
        verify(apiClient).createScript(store, 7200L);
        verify(apiClient).createScript(store, 7500L);
    }

    @Test
    void removesScriptsByConfiguredIdsAndLegacySource() {
        Store store = store();
        ArrayNode scripts = new ObjectMapper().createArrayNode();
        scripts.addObject().put("id", 7100L);
        scripts.addObject().put("id", 7200L);
        scripts.addObject()
                .put("id", 7300L)
                .put("src", "https://app.example.com/assets/nuvemshop-personalizer.js?store=123");
        scripts.addObject()
                .put("id", 7400L)
                .put("src", "https://app.example.com/assets/nuvemshop-checkout.js");
        scripts.addObject()
                .put("id", 7600L)
                .put("src", "https://app.example.com/assets/nuvemshop-storefront-sdk.js");
        when(apiClient.listScripts(store)).thenReturn(scripts);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        service.removePersonalizerScripts(store);

        verify(apiClient).deleteScript(store, 7100L);
        verify(apiClient).deleteScript(store, 7200L);
        verify(apiClient).deleteScript(store, 7300L);
        verify(apiClient).deleteScript(store, 7400L);
        verify(apiClient).deleteScript(store, 7600L);
    }

    @Test
    void diagnoseFlagsConfiguredIdsMissingFromTheStore() {
        Store store = store();
        ArrayNode scripts = new ObjectMapper().createArrayNode();
        scripts.addObject()
                .put("id", 7200L)
                .put("name", "Checkout")
                .put("status", "active")
                .put("location", "checkout")
                .put("is_auto_install", false);
        scripts.addObject()
                .put("id", 9999L)
                .put("name", "Orfao")
                .put("status", "draft")
                .put("location", "store");
        when(apiClient.listScripts(store)).thenReturn(scripts);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        var diagnostics = service.diagnose(store);

        assertThat(diagnostics.error()).isNull();
        assertThat(diagnostics.configuredIds()).containsExactly(7100L, 7200L, 7500L);
        assertThat(diagnostics.missingIds()).containsExactly(7100L, 7500L);
        assertThat(diagnostics.healthy()).isFalse();
        assertThat(diagnostics.scripts()).hasSize(2);
        assertThat(diagnostics.scripts().getFirst().configuredInApp()).isTrue();
        assertThat(diagnostics.scripts().getFirst().loadsInProduction()).isTrue();
        assertThat(diagnostics.scripts().get(1).configuredInApp()).isFalse();
        assertThat(diagnostics.scripts().get(1).loadsInProduction()).isFalse();
    }

    @Test
    void diagnoseDetectsUploadedButUnpublishedVersion() {
        Store store = store();
        ArrayNode scripts = new ObjectMapper().createArrayNode();
        var script = scripts.addObject()
                .put("id", 7500L)
                .put("status", "active")
                .put("location", "store");
        script.putObject("current_version").put("version", "1").put("src", "https://cdn/1.js");
        script.putObject("draft_version").put("version", "2").put("src", "https://cdn/2.js");
        when(apiClient.listScripts(store)).thenReturn(scripts);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("", "", "7500"),
                integrationLogService
        );

        var installed = service.diagnose(store).scripts().getFirst();

        assertThat(installed.currentVersion()).isEqualTo("1");
        assertThat(installed.draftVersion()).isEqualTo("2");
        assertThat(installed.hasUnpublishedDraft()).isTrue();
    }

    @Test
    void diagnoseDoesNotFlagDraftWhenVersionsMatch() {
        Store store = store();
        ArrayNode scripts = new ObjectMapper().createArrayNode();
        var script = scripts.addObject().put("id", 7500L).put("status", "active");
        script.putObject("current_version").put("version", "2");
        script.putObject("draft_version").put("version", "2");
        when(apiClient.listScripts(store)).thenReturn(scripts);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("", "", "7500"),
                integrationLogService
        );

        assertThat(service.diagnose(store).scripts().getFirst().hasUnpublishedDraft()).isFalse();
    }

    @Test
    void diagnoseReportsApiFailureInsteadOfThrowing() {
        Store store = store();
        when(apiClient.listScripts(store)).thenThrow(new IllegalStateException("401 Unauthorized"));

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        var diagnostics = service.diagnose(store);

        assertThat(diagnostics.error()).contains("401 Unauthorized");
        assertThat(diagnostics.configuredIds()).containsExactly(7100L, 7200L, 7500L);
        assertThat(diagnostics.missingIds()).isEmpty();
        assertThat(diagnostics.healthy()).isFalse();
    }

    @Test
    void diagnoseReportsMissingTokenWithoutCallingTheApi() {
        Store store = store();
        store.setAccessToken(null);

        ScriptInstallService service = new ScriptInstallService(
                apiClient,
                properties("7100", "7200", "7500"),
                integrationLogService
        );

        var diagnostics = service.diagnose(store);

        assertThat(diagnostics.error()).contains("sem access token");
        verify(apiClient, never()).listScripts(store);
    }

    private Store store() {
        Store store = new Store();
        store.setStoreId(123L);
        store.setAccessToken("token");
        return store;
    }

    private NuvemshopProperties properties(String scriptId, String checkoutScriptId, String storefrontSdkScriptId) {
        return new NuvemshopProperties(
                "client",
                "secret",
                "https://app.example.com/oauth/callback",
                "https://example.com/{clientId}/authorize",
                "https://example.com/token",
                "https://api.example.com",
                "https://app.example.com",
                "read_products",
                "tests",
                scriptId,
                checkoutScriptId,
                storefrontSdkScriptId
        );
    }
}
