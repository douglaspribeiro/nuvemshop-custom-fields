package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.SupportApp;
import br.com.nuvemcustomfields.entity.SupportTicketStatus;
import br.com.nuvemcustomfields.service.SupportService.TicketSummary;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BackofficeSupportViewTest {
    @Test
    void supportListAndDetailRenderWithoutStoreOrCommercialData() {
        var servlet = new MockServletContext();
        var response = new MockHttpServletResponse();
        var exchange = JakartaServletWebApplication.buildApplication(servlet)
                .buildExchange(new MockHttpServletRequest(servlet), response);
        var context = new WebContext(exchange, Locale.forLanguageTag("pt-BR"));
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode("HTML");
        resolver.setCharacterEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);

        var ticket = new TicketSummary(31L, 25L, SupportApp.CUSTOM_FIELDS, "Caneca Azul",
                SupportTicketStatus.OPEN, Instant.EPOCH);
        context.setVariables(Map.of("supportReadOnly", true, "openTickets", 1, "tickets", List.of(ticket),
                "statuses", SupportTicketStatus.values(), "ticket", ticket, "messages", List.of(),
                "attachmentsByMessage", Map.of(), "assetVersion", "unit"));

        assertThat(engine.process("backoffice/support", context))
                .contains("Caneca Azul", "/backoffice/support/31", "Filtrar")
                .doesNotContain("Sugestões dos lojistas", "<th>Plano</th>");
        assertThat(engine.process("backoffice/support-ticket", context))
                .contains("Caneca Azul", ">25<").doesNotContain("Ver loja", "Plano do chamado", "Responder");
    }
}
