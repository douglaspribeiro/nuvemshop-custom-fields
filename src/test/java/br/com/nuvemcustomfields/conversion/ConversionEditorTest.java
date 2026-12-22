package br.com.nuvemcustomfields.conversion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

class ConversionEditorTest {
    private final ConversionCampaigns campaigns = mock(ConversionCampaigns.class);
    private final ConversionEditor editor = new ConversionEditor(campaigns);

    @Test
    void nativeMerchantSessionAloneCannotOpenTheCampaignPanel() {
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, ConversionFixture.BR.storeId);
        assertThatThrownBy(() -> editor.list(request, new ExtendedModelMap()))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode().value()).isEqualTo(403));
        verifyNoInteractions(campaigns);
    }

    @Test
    void showsTheEmptyListAndOnlyTheAuthorizedAppInTheSwitcher() {
        var request = signedIn(ConversionFixture.BR);
        var grant = ConversionSession.require(request);
        var model = new ExtendedModelMap();
        when(campaigns.list(grant)).thenReturn(new ConversionCampaigns.Panel(owner(ConversionFixture.BR), List.of()));

        var html = render(editor.list(request, model), request, model);
        assertThat(html).contains("Nenhuma campanha criada", "data-app-theme=\"conversion\"",
                "href=\"/conversion/campaigns/new\"", "aria-current=\"true\"", "Loja fictícia BR")
                .doesNotContain("href=\"/admin\"", "href=\"/admin/apps/complements\"", "href=\"/avise-me/painel\"",
                        "/publish", "/pause");
    }

    @Test
    void showsSpanishStatusFeedbackAndTimeInTheInstallationTimeZone() {
        var request = signedIn(ConversionFixture.AR);
        var model = new ExtendedModelMap();
        var row = new ConversionCampaigns.CampaignView(51, 1, copy(), Set.of(900001L), null, null, true, true,
                Instant.parse("2026-12-15T02:00:00Z"));
        when(campaigns.list(ConversionSession.require(request)))
                .thenReturn(new ConversionCampaigns.Panel(owner(ConversionFixture.AR), List.of(row)));
        model.addAttribute("notice", "conversion.notice.published");
        model.addAttribute("error", "conversion.error.stale");

        var html = render(editor.list(request, model), request, model);
        assertThat(html).contains("Campañas", "Cambios en el borrador", "23:00", "America/Argentina/Buenos_Aires",
                "Campaña publicada.", "role=\"status\"", "role=\"alert\"", "action=\"/conversion/campaigns/51/publish\"",
                "action=\"/conversion/campaigns/51/pause\"");
    }

    @Test
    void rejectsForgedProductIdsAndKeepsAttemptedCopyEscaped() {
        var request = signedIn(ConversionFixture.AR);
        var grant = ConversionSession.require(request);
        when(campaigns.editPage(grant, null)).thenReturn(new ConversionCampaigns.Panel(owner(ConversionFixture.AR), List.of()));
        var form = new ConversionEditor.CampaignForm("<strong>Colección</strong>", "Mensaje", "#ffffff", "#000000",
                List.of(900003L), 0, null, false, null, null, null, null, false, null);
        var model = new ExtendedModelMap();
        model.addAttribute("campaignForm", form);
        var response = new MockHttpServletResponse();

        String view = editor.save(null, form, new BeanPropertyBindingResult(form, "campaignForm"), grant.csrf(),
                request, response, model, new RedirectAttributesModelMap());
        var html = render(view, request, model);
        assertThat(response.getStatus()).isEqualTo(422);
        assertThat(html).contains("Selecciona al menos un producto del catálogo de esta tienda.", "Taza de prueba",
                "&lt;strong&gt;Colección&lt;/strong&gt;", "data-placeholder=\"Título de la campaña\"",
                "Escritorio", "Móvil");
        assertThat(html).doesNotContain("<strong>Colección</strong>", "Caneca de teste");
        verify(campaigns, never()).save(any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void requiresCsrfForEveryMutationBeforeCallingTheService() {
        var request = signedIn(ConversionFixture.AR);
        var flash = new RedirectAttributesModelMap();
        assertThatThrownBy(() -> editor.publish(51, 1, null, request, flash)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> editor.pause(51, "wrong", request, flash)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> editor.revoke("wrong", request)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> editor.save(null, null, null, "", request, null, null, flash))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(campaigns);
    }

    @Test
    void savesAnAllowedDraftAndShowsSuccessThroughRedirect() {
        var request = signedIn(ConversionFixture.BR);
        var grant = ConversionSession.require(request);
        when(campaigns.editPage(grant, null)).thenReturn(new ConversionCampaigns.Panel(owner(ConversionFixture.BR), List.of()));
        var form = new ConversionEditor.CampaignForm("Título", "Mensagem", "#ffffff", "#000000", List.of(900001L), 0, 900002L, false, null, null, null, null, false, null);
        var flash = new RedirectAttributesModelMap();
        var page = editor.save(null, form, new BeanPropertyBindingResult(form, "campaignForm"), grant.csrf(), request,
                new MockHttpServletResponse(), new ExtendedModelMap(), flash);

        assertThat(page).isEqualTo("redirect:/conversion/campaigns");
        assertThat(flash.getFlashAttributes().get("notice")).isEqualTo("conversion.notice.saved");
        verify(campaigns).save(grant, null, 0, copy(), Set.of(900001L), 900002L, null);
    }

    @Test
    void savesAndReopensBannerDatesInTheStoreZone() {
        var request = signedIn(ConversionFixture.BR);
        var grant = ConversionSession.require(request);
        var owner = owner(ConversionFixture.BR);
        when(campaigns.editPage(grant, 51L)).thenReturn(new ConversionCampaigns.Panel(owner, List.of()));
        var form = new ConversionEditor.CampaignForm("Título", "Mensagem", "#ffffff", "#000000", List.of(900001L),
                1, null, true, "2030-01-01T09:00", "2030-01-02T09:00", "https://loja.example/oferta",
                "Ver regras", true, "Em pedidos acima de R$ 100");

        assertThat(editor.save(51L, form, new BeanPropertyBindingResult(form, "campaignForm"), grant.csrf(), request,
                new MockHttpServletResponse(), new ExtendedModelMap(), new RedirectAttributesModelMap()))
                .isEqualTo("redirect:/conversion/campaigns");
        var banner = new CampaignBanner(Instant.parse("2030-01-01T12:00:00Z"), Instant.parse("2030-01-02T12:00:00Z"),
                "https://loja.example/oferta", "Ver regras", true, "Em pedidos acima de R$ 100");
        verify(campaigns).save(grant, 51L, 1, copy(), Set.of(900001L), null, banner);
        var entry = new ConversionCampaigns.CampaignView(51, 2, copy(), Set.of(900001L), null, banner, false, false, null);
        when(campaigns.editPage(grant, 51L)).thenReturn(new ConversionCampaigns.Panel(owner, List.of(entry)));
        var model = new ExtendedModelMap();
        assertThat(render(editor.edit(51L, request, model), request, model)).contains("2030-01-01T09:00",
                "2030-01-02T09:00", "https://loja.example/oferta", "Ver regras", "Em pedidos acima de R$ 100");
    }

    private static MockHttpServletRequest signedIn(ConversionFixture region) {
        var request = new MockHttpServletRequest();
        ConversionSession.start(request, region.storeId, region.name());
        return request;
    }

    private static ConversionCampaigns.Owner owner(ConversionFixture region) {
        return new ConversionCampaigns.Owner(region.storeName, region.name(), region.zone);
    }

    private static CampaignCopy copy() {
        return CampaignCopy.from("Título", "Mensagem", "#ffffff", "#000000");
    }

    private static String render(String view, MockHttpServletRequest request, Map<String, Object> model) {
        var templates = new ClassLoaderTemplateResolver();
        templates.setPrefix("templates/");
        templates.setSuffix(".html");
        templates.setCharacterEncoding("UTF-8");
        var messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(templates);
        engine.setMessageSource(messages);
        var servletContext = new MockServletContext();
        var exchange = JakartaServletWebApplication.buildApplication(servletContext)
                .buildExchange(new MockHttpServletRequest(servletContext), new MockHttpServletResponse());
        var context = new WebContext(exchange, (Locale) request.getAttribute(AppLocaleResolver.REQUEST_KEY));
        context.setVariables(model);
        return engine.process(view, context);
    }
}
