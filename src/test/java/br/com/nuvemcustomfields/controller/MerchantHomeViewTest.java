package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.dto.PlanUsage;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

import static org.assertj.core.api.Assertions.assertThat;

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
        assertThat(html).doesNotContain("merchant-home-nav.js", "aria-controls=\"merchant-home-menu\"");
    }

    private static String render(String view, String locale, Map<String, Object> model) {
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
        context.setVariables(model);
        return engine.process(view, context);
    }
}
