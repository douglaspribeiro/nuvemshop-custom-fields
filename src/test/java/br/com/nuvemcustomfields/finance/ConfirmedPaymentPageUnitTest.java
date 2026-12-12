package br.com.nuvemcustomfields.finance;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static br.com.nuvemcustomfields.BackofficeTestSession.backofficeAdmin;
import static br.com.nuvemcustomfields.BackofficeTestSession.testOperatorAccounts;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ConfirmedPaymentPageUnitTest {
    private final FinancialLedger ledger = mock(FinancialLedger.class);
    private final ConfirmedPaymentComparison comparison = spy(new ConfirmedPaymentComparison(ledger));
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var templateResolver = new ClassLoaderTemplateResolver();
        templateResolver.setPrefix("templates/");
        templateResolver.setSuffix(".html");
        templateResolver.setCharacterEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(templateResolver);
        var resolver = new ThymeleafViewResolver();
        resolver.setCharacterEncoding("UTF-8");
        resolver.setTemplateEngine(engine);
        var controller = new FinancialController(ledger, new FinancialAgenda(ledger), mock(FinancialImport.class),
                mock(FinancialSynchronizer.class), comparison);
        mvc = MockMvcBuilders.standaloneSetup(controller).addInterceptors(new BackofficeSessionInterceptor(testOperatorAccounts()))
                .setViewResolvers(resolver).build();
    }

    @Test
    void refusesAnonymousBeforeReadingFinance() throws Exception {
        mvc.perform(get("/backoffice/finance")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/backoffice/login"));
        verifyNoInteractions(ledger);
    }

    @Test
    void rendersTheAccessibleComparisonAndKeepsTheAgendaFilters() throws Exception {
        String date = LocalDate.now(ConfirmedPaymentComparison.ZONE).withDayOfMonth(1).minusDays(1).toString();
        when(ledger.entries()).thenReturn(List.of(
                ConfirmedPaymentComparisonTest.payment("paid-usd", date, "USD", "2.37"),
                ConfirmedPaymentComparisonTest.payment("paid-brl", date, "BRL", "95.00")));
        when(ledger.coverage()).thenReturn(List.of(Map.of("environment", "PRODUCTION", "error_message", "Consulta pendente",
                "provider", "EFI", "account_key", "default", "coverage", "Teste", "scope_key", "EFI",
                "attempted_at", date, "succeeded_at", date)));
        mvc.perform(get("/backoffice/finance").session(operator()).param("view", "list")
                        .param("stage", "PAYMENT").param("comparisonCurrency", "USD"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("Bruto observado (USD)")))
                .andExpect(content().string(containsString("2.37")))
                .andExpect(content().string(containsString("Data documentada sem horário")))
                .andExpect(content().string(containsString("Há consultas de produção pendentes")))
                .andExpect(content().string(containsString("href=\"/backoffice/finance/paid-usd\"")))
                .andExpect(content().string(not(containsString("href=\"/backoffice/finance/paid-brl\""))))
                .andExpect(content().string(containsString("name=\"view\" value=\"list\"")));
        verify(ledger, times(1)).entries();
    }

    @Test
    void differentiatesEmptyComparisonAndQueryFailure() throws Exception {
        mvc.perform(get("/backoffice/finance").session(operator())).andExpect(status().isOk())
                .andExpect(content().string(containsString("Nenhum pagamento recebido")));
        doThrow(new DataRetrievalFailureException("internal")).when(comparison).compare(anyList(), isNull(), any());
        mvc.perform(get("/backoffice/finance").session(operator())).andExpect(status().isOk())
                .andExpect(content().string(containsString("Comparativo indisponível")))
                .andExpect(content().string(not(containsString("Nenhum pagamento recebido"))));
        when(ledger.entries()).thenThrow(new DataRetrievalFailureException("internal"));
        mvc.perform(get("/backoffice/finance").session(operator())).andExpect(status().isServiceUnavailable())
                .andExpect(content().string(containsString("Dados financeiros indisponíveis")));
    }

    @Test
    void rendersGatewayAmountsEvenWithoutAnyDatedPayments() throws Exception {
        when(ledger.entries()).thenReturn(List.of(ConfirmedPaymentComparisonTest.payment("undated", null, "BRL", "95")));

        mvc.perform(get("/backoffice/finance").session(operator())).andExpect(status().isOk())
                .andExpect(content().string(containsString("Pagamentos recebidos sem data informada")))
                .andExpect(content().string(containsString("95 BRL · 1 cobrança(s)")))
                .andExpect(content().string(containsString("href=\"/backoffice/finance/undated\"")))
                .andExpect(content().string(not(containsString("Nenhum pagamento recebido"))));
    }

    private static MockHttpSession operator() {
        var session = new MockHttpSession();
        backofficeAdmin(session);
        return session;
    }
}
