package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.cashback.CashbackPanelAccess;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.MerchantUiModelInterceptor;
import br.com.nuvemcustomfields.dto.PlanUsage;
import br.com.nuvemcustomfields.entity.MerchantInterfacePreference.Choice;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.restock.RestockAccess;
import br.com.nuvemcustomfields.service.MerchantInterfaceService;
import br.com.nuvemcustomfields.service.SupportService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.servlet.ModelAndView;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MerchantHomeViewTest {
    @ParameterizedTest
    @CsvSource({"pt-BR,Menu do aplicativo,Configurar primeiro produto",
                "es-AR,Menú de la aplicación,Configurar primer producto"})
    void firstVisitShowsTheSharedNavigationAndOneOnboardingAction(String locale, String menu, String action) {
        String html = render("admin/index", locale, Map.of("appsMenuVisible", true, "productComplementsVisible", true));
        assertThat(html).contains("aria-controls=\"merchant-home-menu\"", "aria-expanded=\"false\"",
                "href=\"#merchant-home-main\"", "class=\"apps-switcher\"", "aria-current=\"step\"",
                "data-home-primary href=\"/admin/products\"", menu, action);
        assertThat(html.split("data-home-primary", -1)).hasSize(2);
    }

    @Test
    void selectedProductContinuesAtItsFieldEditorAndDeniedAppsAreHidden() {
        var rule = new PersonalizationRule();
        rule.setProductId(71L);
        rule.setProductName("Caneca <b>da loja</b>");
        String html = render("admin/index", "pt-BR", Map.of("setupRule", rule));
        assertThat(html).containsPattern("data-home-primary\\s+href=\"/admin/products/71/fields\"")
                .contains("Passo 2 de 2", "Caneca &lt;b&gt;da loja&lt;/b&gt;");
        assertThat(html).doesNotContain("href=\"/admin/apps/complements\"", "class=\"apps-switcher\"");
        assertThat(html.split("data-home-primary", -1)).hasSize(2);
    }

    @Test
    void establishedHomeShowsUsageTasksAndBillingWarning() {
        var alert = new ConfigurationPlanModelAdvice.BillingAlert("overdue", null, "/admin/billing/reactivate");
        String html = render("admin/index", "pt-BR", Map.of(
                "configuredFields", 3, "usage", new PlanUsage(PlanType.FREE, 1, 1, 3, 5),
                "planPausedProductIds", Set.of(71L), "billingAlert", alert, "error", "Não salvou"));
        assertThat(html).contains("Resumo das personalizações", "Confira na loja", "Pedidos personalizados",
                "href=\"/admin/billing/reactivate\"", "role=\"alert\"", "Não salvou");
        assertThat(html).doesNotContain("id=\"merchant-home-start-title\"");
    }

    @Test
    void integratedComplementsKeepsItsSwitcherAndNewOfferAction() {
        String html = render("admin/complements", "es-AR", Map.of(
                "offerGroups", Map.of(), "appsMenuVisible", true, "productComplementsVisible", true));
        assertThat(html).contains("aria-controls=\"merchant-home-menu\"", "href=\"#merchant-home-main\"",
                "class=\"apps-switcher\"", "data-home-primary href=\"/admin/apps/complements/new\"",
                "Nueva oferta", "Todavía no hay ofertas");
    }

    @Test
    void standaloneComplementsKeepsItsOwnSettingsAndDoesNotLinkToTheNcHome() {
        String html = render("admin/complements", "pt-BR", Map.of(
                "offerGroups", Map.of(), "standaloneComplements", true, "productComplementsVisible", true));
        assertThat(html).contains("href=\"/admin/apps/complements/settings\"", "href=\"/admin/apps/complements/new\"");
        assertThat(html).doesNotContain("href=\"/admin\"", "class=\"apps-switcher\"");
    }

    @Test
    void classicHomeKeepsItsOriginalNavigationWithoutThePreviewScript() {
        String html = render("admin/classic/index", "pt-BR", Map.of("newMerchantUi", false));
        assertThat(html).contains("merchant-classic.css", "merchant-nav");
        assertThat(html).doesNotContain("merchant-home-nav.js", "aria-controls=\"merchant-home-menu\"", "merchant-app-theme.css");
    }

    @ParameterizedTest
    @CsvSource({"pt-BR,Complementos de Produto,Atual", "es-AR,Complementos de Producto,Actual"})
    void directRoutesIdentifyTheCurrentAppWithoutDependingOnThePreviousPage(String locale, String complements, String current) {
        var switches = Map.<String, Object>of("appsMenuVisible", true, "productComplementsVisible", true,
                "restockVisible", true, "offerGroups", Map.of());
        String nc = render("admin/apps", locale, switches);
        String ncHome = render("admin/index", locale, switches);
        String offers = render("admin/complements", locale, switches);
        String reloadedOffers = render("admin/complements", locale, switches);
        assertThat(nc).contains("merchant-app-theme.css", "<header class=\"merchant-topbar\" data-app-theme=\"nc\">",
                "href=\"/admin\" class=\"apps-row\" data-app-theme=\"nc\" aria-current=\"true\"",
                "href=\"/admin/apps\" aria-current=\"page\"");
        assertThat(offers).isEqualTo(reloadedOffers).contains(
                "<header class=\"merchant-topbar\" data-app-theme=\"complements\">",
                "href=\"/admin/apps/complements\" class=\"apps-row\" data-app-theme=\"complements\" aria-current=\"true\"",
                "href=\"/admin/apps/complements\" aria-current=\"page\"",
                "class=\"merchant-brand\" href=\"/admin/apps/complements\"",
                "aria-hidden=\"true\">◇</span>", complements, current,
                "class=\"button primary\" data-home-primary href=\"/admin/apps/complements/new\"");
        assertThat(ncHome).contains("<header class=\"merchant-topbar\" data-app-theme=\"nc\">", "src=\"/images/logo.gif\"");
    }

    @Test
    void directStandaloneSettingsKeepTheComplementThemeAndOriginalAccess() {
        String html = render("admin/complement-settings", "es-AR", Map.of("standaloneComplements", true));
        assertThat(html).contains("<header class=\"merchant-topbar\" data-app-theme=\"complements\">",
                "Complementos de Producto").containsPattern("href=\"/admin/apps/complements/settings\"\\s+aria-current=\"page\"")
                .doesNotContain("class=\"apps-switcher\"", "href=\"/admin\"");
    }

    @Test
    void unavailableAppsKeepDiscoveryDestinationsAndOnlyAuthorizedAppsCanOpen() {
        String html = render("admin/index", "pt-BR", Map.of("restockVisible", true));
        assertThat(html).contains("class=\"apps-discover\" data-app-theme=\"favorites\"",
                "href=\"/avise-me/painel\" class=\"apps-row\" data-app-theme=\"restock\"")
                .doesNotContain("href=\"/admin/apps/complements\"");
        String discovery = render("admin/index", "pt-BR", Map.of("productComplementsVisible", true, "appsMenuVisible", true));
        assertThat(discovery).contains("class=\"apps-discover\" data-app-theme=\"restock\"", "href=\"/avise-me\"")
                .doesNotContain("href=\"/avise-me/painel\"");
    }

    @ParameterizedTest
    @CsvSource({
        "pt-BR,Avise-me,Quando alguém pedir um aviso",
        "es-AR,Avísame,Cuando alguien pida un aviso"
    })
    void restockPanelUsesTheSameIdentityAsTheSwitcher(String locale, String name, String empty) {
        String panel = render("restock/panel", locale, Map.of("rows", List.of(), "reports", List.of()));
        assertThat(panel).contains("class=\"restock-panel\" data-app-theme=\"restock\"", "merchant-app-theme.css",
                "role=\"status\"", "aria-hidden=\"true\">♧</span>", name, empty,
                "href=\"/support/?app=restock\"").doesNotContain("href=\"/admin\"");
        String sharedPanel = render("restock/panel", locale, Map.of("rows", List.of(), "reports", List.of(), "shared", true));
        assertThat(sharedPanel).contains("href=\"/admin\"");
    }

    @ParameterizedTest
    @CsvSource({"false,true", "false,false", "true,true", "true,false"})
    void restockSupportOffersPanelOnlyWithAuthorizedAccess(boolean standalone, boolean authorized) {
        var request = new MockHttpServletRequest("GET", "/support/");
        var session = request.getSession();
        var store = new Store();
        store.setStoreId(42L);
        store.setStoreName("Loja de exemplo");
        var stores = mock(StoreRepository.class);
        var restock = mock(RestockAccess.class);
        var features = mock(FeatureAccessProperties.class);
        var preferences = mock(MerchantInterfaceService.class);
        var support = mock(SupportService.class);
        if (standalone) {
            session.setAttribute(RestockAccess.SESSION, 42L);
            when(restock.standalone(42L)).thenReturn(authorized ? Optional.of(store) : Optional.empty());
        } else {
            session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 42L);
            when(stores.findActiveByStoreId(42L)).thenReturn(Optional.of(store));
            when(restock.store(42L)).thenReturn(authorized ? Optional.of(store) : Optional.empty());
        }
        when(preferences.isEligible(42L)).thenReturn(true);
        when(preferences.getChoice(42L)).thenReturn(Optional.of(Choice.PREVIEW));

        var controller = new PublicPagesController(stores, support, null, null, preferences, null, features, restock, mock(br.com.nuvemcustomfields.service.IntegrationLogService.class));
        var advice = new FeatureAppsMenuModelAdvice(features, restock, mock(CashbackPanelAccess.class));
        var model = new ExtendedModelMap();
        model.addAttribute("restockVisible", advice.restockVisible(request));
        model.addAttribute("appsMenuVisible", advice.appsMenuVisible(request));
        model.addAttribute("productComplementsVisible", advice.productComplementsVisible(request));
        model.addAttribute("standaloneComplements", advice.standaloneComplements(request));
        String template = controller.support("restock", session, model);
        var view = new ModelAndView(template, model);
        new MerchantUiModelInterceptor(preferences).postHandle(request, new MockHttpServletResponse(), controller, view);

        assertThat(view.getModel()).containsEntry("restockVisible", false)
                .containsEntry("restockSupportPanelVisible", authorized);
        String html = render(template, "es-AR", view.getModel());
        if (authorized) {
            assertThat(html).contains("<header class=\"merchant-topbar\" data-app-theme=\"restock\">",
                    "class=\"merchant-brand\" href=\"/avise-me/painel\"", "Avísame");
            if (standalone) {
                assertThat(html).doesNotContain("class=\"apps-switcher\"");
            } else {
                assertThat(html).contains("href=\"/avise-me/painel\" class=\"apps-row\" data-app-theme=\"restock\"")
                        .containsPattern("data-app-theme=\"restock\"\\s+aria-current=\"true\"");
            }
        } else {
            assertThat(html).doesNotContain("data-app-theme=\"restock\"", "href=\"/avise-me/painel\"");
        }
    }

    @ParameterizedTest
    @CsvSource({"nc", "complements", "favorites", "restock", "cashback"})
    void appTokensMaintainContrastForTextActionsAndFocus(String app) throws IOException {
        try (var resource = getClass().getResourceAsStream("/static/styles/merchant-app-theme.css")) {
            String css = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
            var palette = Pattern.compile("\\[data-app-theme=\"" + app + "\"\\][^{]*\\{\\s*"
                    + "--app-accent: (#\\w{6});\\s*--app-accent-hover: (#\\w{6});\\s*"
                    + "--app-accent-tint: (#\\w{6});").matcher(css);
            assertThat(palette.find()).isTrue();
            assertThat(contrast(palette.group(1), "#ffffff")).isGreaterThanOrEqualTo(4.5);
            assertThat(contrast(palette.group(2), "#ffffff")).isGreaterThanOrEqualTo(4.5);
            assertThat(contrast(palette.group(2), palette.group(3))).isGreaterThanOrEqualTo(4.5);
            assertThat(contrast(palette.group(1), palette.group(3))).isGreaterThanOrEqualTo(3.0);
        }
    }

    @ParameterizedTest
    @CsvSource({"pt-BR,Resultados do Cashback,Atual", "es-AR,Resultados de Cashback,Actual"})
    void cashbackUsesItsOwnIdentityAndKeepsOtherAppsSelectable(String locale, String results, String current) {
        var switches = Map.<String, Object>of("cashbackPanelVisible", true, "productComplementsVisible", true,
                "restockVisible", true);
        String html = render("cashback/panel", locale, switches);
        assertThat(html).contains("<header class=\"merchant-topbar\" data-app-theme=\"cashback\">",
                "class=\"merchant-brand-mark cashback-icon\"", "href=\"#merchant-home-main\"",
                "aria-controls=\"merchant-home-menu\"", "href=\"/admin/apps/cashback\" aria-current=\"page\"",
                "href=\"/admin/apps/complements\" class=\"apps-row\"", "href=\"/avise-me/painel\" class=\"apps-row\"",
                "Nuvem Cashback", results, current);
        assertThat(html).containsPattern("data-app-theme=\"cashback\"\\s+aria-current=\"true\"")
                .doesNotContain("href=\"/admin/billing\"", "cashback-directory-card");
        assertThat(html).isEqualTo(render("cashback/panel", locale, switches));
        assertThat(render("admin/index", locale, Map.of("cashbackPanelVisible", true)))
                .contains("class=\"apps-switcher\"", "href=\"/admin/apps/cashback\"");
        assertThat(render("admin/index", locale, Map.of("cashbackPanelVisible", false)))
                .doesNotContain("href=\"/admin/apps/cashback\"");
    }

    @Test
    void cashbackLinksAreAvailableOnBothDirectoryLayoutsOnlyWhenAuthorized() {
        var classic = Map.<String, Object>of("newMerchantUi", false, "cashbackPanelVisible", true);
        assertThat(render("admin/classic/apps", "pt-BR", classic)).contains(
                "merchant-app-theme.css", "cashback-directory-card", "href=\"/admin/apps/cashback\"");
        assertThat(render("admin/apps", "es-AR", Map.of("cashbackPanelVisible", true))).contains(
                "cashback-directory-card", "Consultá la instalación de Cashback de la tienda.");
        assertThat(render("admin/classic/apps", "pt-BR", Map.of("newMerchantUi", false)))
                .doesNotContain("href=\"/admin/apps/cashback\"");
        assertThat(render("cashback/unavailable", "es-AR", Map.of("cashbackPanelTemporary", true)))
                .contains("No se pudo confirmar el acceso ahora.", "Intentar de nuevo", "href=\"/admin/apps/cashback\"")
                .doesNotContain("apps-switcher");
    }

    @Test
    void independentCashbackUsesItsOwnLinksEvenWithOtherAppModelFlags() {
        String html = render("cashback/panel", "es-AR", Map.of("cashbackStandalone", true,
                "cashbackPanelVisible", true, "productComplementsVisible", true, "restockVisible", true));
        assertThat(html).contains("class=\"merchant-brand\" href=\"/cashback/panel\"",
                "href=\"/cashback/panel\" aria-current=\"page\"", "Widget autorizado para mostrar ofertas cuando el canje esté disponible.")
                .doesNotContain("class=\"apps-switcher\"", "href=\"/admin", "Plan FREE");
        assertThat(render("cashback/unavailable", "es-AR",
                Map.of("cashbackStandalone", true, "cashbackPanelTemporary", false)))
                .contains("href=\"/cashback/install\"").doesNotContain("href=\"/admin\"");
    }

    private static double contrast(String first, String second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private static double luminance(String hex) {
        return .2126 * linearChannel(hex, 1) + .7152 * linearChannel(hex, 3) + .0722 * linearChannel(hex, 5);
    }

    private static double linearChannel(String hex, int start) {
        double channel = Integer.parseInt(hex.substring(start, start + 2), 16) / 255.0;
        return channel <= .04045 ? channel / 12.92 : Math.pow((channel + .055) / 1.055, 2.4);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void previewGatesCatalogActionsExamplesAndStyles(boolean preview) {
        var product = new br.com.nuvemcustomfields.dto.ProductSummary(87L, "Caneca");
        var catalog = render("admin/products", "pt-BR", Map.of(
                "newMerchantUi", preview, "products", List.of(product),
                "productPage", new br.com.nuvemcustomfields.dto.ProductPage(List.of(product), 1, 50, 1, false, null),
                "configuredProductIds", Set.of(), "configuredFieldProductIds", Set.of(),
                "usage", new PlanUsage(PlanType.FREE, 1, 1, 0, 5)), Set.of(".merchant-product-list"));
        var examples = render("admin/fields", "pt-BR", Map.of("newMerchantUi", preview, "canAddField", true),
                Set.of(".field-examples"));
        var styles = render("fragments/merchant-shell", "pt-BR", Map.of("newMerchantUi", preview),
                Set.of("stylesheet", "workspaceStylesheet"));
        if (preview) {
            assertThat(catalog).contains("/admin/billing").doesNotContain("/87/fields");
            assertThat(examples).contains("data-field-examples");
            assertThat(styles).contains("/merchant.css", "/merchant-app-theme.css", "/merchant-workspace.css")
                    .doesNotContain("/merchant-classic.css");
        } else {
            assertThat(catalog).contains("/87/fields", "disabled").doesNotContain("/admin/billing");
            assertThat(examples).doesNotContain("data-field-examples");
            assertThat(styles).contains("/merchant-classic.css")
                    .doesNotContain("/merchant.css", "/merchant-app-theme.css", "/merchant-workspace.css");
        }
    }

    @ParameterizedTest
    @CsvSource({"pt-BR,Operação", "es-AR,Operación"})
    void groupsTasksOnlyForTheNcPreview(String locale, String operations) {
        String html = render("admin/index", locale, Map.of());
        assertThat(html).contains("id=\"nc-nav-operations\"", operations, "class=\"nc-context\"");
        assertThat(render("admin/classic/index", locale, Map.of("newMerchantUi", false)))
                .doesNotContain("nc-nav-operations", "nc-context");
        assertThat(render("admin/complements", locale, Map.of("offerGroups", Map.of())))
                .doesNotContain("nc-nav-operations", "nc-context");
    }

    @Test
    void orderLinePreviewBelongsToEachIntegratedOffer() {
        var appearance = new br.com.nuvemcustomfields.complements.ComplementOffers.Appearance(
                true, "#ffffff", "#222222", "#8a560b", true, true);
        var offers = List.of("Papel", "Laço").stream().map(name ->
                new br.com.nuvemcustomfields.complements.ComplementOffers.Offer(
                        java.util.UUID.randomUUID().toString(), 1L, "Presente", 2L, 3L, name, name, "",
                        true, appearance, "READY")).toList();
        var groups = Map.of(1L, offers);
        String integrated = render("admin/complements", "pt-BR", Map.of("offerGroups", groups, "csrf", "test"));
        assertThat(integrated).contains("integrated-complements", "Papel", "Laço");
        assertThat(integrated.split("data-order-calculation", -1)).hasSize(3);
        assertThat(render("admin/complements", "es-AR", Map.of(
                "standaloneComplements", true, "offerGroups", groups, "csrf", "test")))
                .doesNotContain("integrated-complements", "data-order-line");
    }

    private static String render(String view, String locale, Map<String, Object> model) {
        return render(view, locale, model, null);
    }

    private static String render(String view, String locale, Map<String, Object> model, Set<String> selectors) {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.setMessageSource(messages);

        var servletContext = new MockServletContext();
        var exchange = JakartaServletWebApplication.buildApplication(servletContext)
                .buildExchange(new MockHttpServletRequest(servletContext), new MockHttpServletResponse());
        var context = new WebContext(exchange, Locale.forLanguageTag(locale));
        var store = new Store();
        store.setStoreId(42L);
        store.setStoreName("Loja de exemplo");
        context.setVariables(Map.of("store", store, "usage", new PlanUsage(PlanType.FREE, 0, 1, 0, 5),
                "configuredFields", 0, "merchantNews", List.of(), "newMerchantUi", true,
                "backofficeStoreMode", false, "appsMenuVisible", false, "productComplementsVisible", false));
        if ("cashback/panel".equals(view)) {
            var start = java.time.LocalDateTime.parse("2026-12-01T00:00:00");
            context.setVariable("cashbackDashboard", new EmptyDashboard(false, start, start.plusMonths(1), List.of(), null));
            context.setVariable("cashbackWidgetCsrf", "example-token");
        }
        context.setVariables(model);
        return engine.process(view, selectors, context);
    }
    public record EmptyDashboard(boolean paused, java.time.LocalDateTime start, java.time.LocalDateTime end,
                                 List<?> metrics, Long creditLimit) {}

}
