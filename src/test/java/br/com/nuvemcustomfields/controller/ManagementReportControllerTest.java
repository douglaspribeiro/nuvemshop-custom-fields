package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.dto.ManagementReport;
import br.com.nuvemcustomfields.dto.PlanPerformanceReport;
import br.com.nuvemcustomfields.dto.SubscriptionReportRow;
import br.com.nuvemcustomfields.dto.SubscriptionReportSelection;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.ManagementReportService;
import br.com.nuvemcustomfields.service.PlanPerformanceReportService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static br.com.nuvemcustomfields.BackofficeTestSession.backofficeAdmin;
import static br.com.nuvemcustomfields.BackofficeTestSession.testOperatorAccounts;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ManagementReportControllerTest {
    private static final LocalDate ORDER_DAY = LocalDate.of(2026, 9, 10);
    private static final LocalDate SUBSCRIPTION_DAY = LocalDate.of(2026, 10, 3);
    private static final String REPORT = "/backoffice/reports";
    private static final String SUBSCRIPTION_CSV = REPORT + "/subscriptions.csv";

    private final ManagementReportService management = mock(ManagementReportService.class);
    private final PlanPerformanceReportService performance = mock(PlanPerformanceReportService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ManagementReportController(management, performance,
                    mock(br.com.nuvemcustomfields.service.BuyerStorageUsageService.class)))
            .addInterceptors(new BackofficeSessionInterceptor(testOperatorAccounts())).build();

    @Test
    void appliesTheSameSubscriptionSelectionToPageAndCsvWithoutChangingOrderPeriod() throws Exception {
        var rows = List.of(row(1L, " =HYPERLINK(\"test\")", "BRL", "19.99", SUBSCRIPTION_DAY),
                row(2L, "Loja USD", "USD", "12.00", SUBSCRIPTION_DAY),
                row(3L, "Fora da seleção", "BRL", "31.00", SUBSCRIPTION_DAY.plusDays(1)),
                row(4L, "Sem data", "BRL", "25.00", null));
        when(management.report()).thenReturn(report(rows));
        when(performance.report(ORDER_DAY, ORDER_DAY))
                .thenReturn(new PlanPerformanceReport(ORDER_DAY, ORDER_DAY, List.of(), List.of(), List.of()));

        var page = mvc.perform(get(REPORT).session(operator()).param("from", ORDER_DAY.toString())
                        .param("to", ORDER_DAY.toString()).param("subscriptionAxis", "NEXT_CHARGE")
                        .param("subscriptionFrom", SUBSCRIPTION_DAY.toString())
                        .param("subscriptionTo", SUBSCRIPTION_DAY.toString()))
                .andExpect(status().isOk()).andExpect(view().name("backoffice/reports"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getModelAndView();
        var selection = (SubscriptionReportSelection) page.getModel().get("subscriptionSelection");
        assertThat(selection.rows()).extracting(SubscriptionReportRow::id).containsExactly(1L, 2L);
        assertThat(selection.mrrByCurrency()).isEqualTo(
                Map.of("BRL", new BigDecimal("19.99"), "USD", new BigDecimal("12.00")));
        assertThat(selection.withoutDate()).isEqualTo(1);

        var csv = mvc.perform(get(SUBSCRIPTION_CSV).session(operator()).param("subscriptionAxis", "NEXT_CHARGE")
                        .param("subscriptionFrom", SUBSCRIPTION_DAY.toString())
                        .param("subscriptionTo", SUBSCRIPTION_DAY.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=assinaturas.csv"))
                .andExpect(content().contentType("text/csv;charset=UTF-8"))
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).startsWith("\uFEFFTipo;Data de referência;De;Até;Moeda;MRR estimado;")
                .contains("\"Assinatura\";\"Próxima cobrança registrada\";\"2026-10-03\";\"2026-10-03\";\"BRL\";19.99",
                        "\"Total da seleção\";\"Próxima cobrança registrada\";\"2026-10-03\";\"2026-10-03\";\"BRL\";19.99",
                        "\"Total da seleção\";\"Próxima cobrança registrada\";\"2026-10-03\";\"2026-10-03\";\"USD\";12.00",
                        "\"' =HYPERLINK(\"\"test\"\")\"", "\"Não informado\"", "\"Não disponível no sistema\"")
                .doesNotContain("Fora da seleção", "Sem data");
        assertThat(csv.lines()).hasSize(5);
        verify(performance).report(ORDER_DAY, ORDER_DAY);
        verifyNoMoreInteractions(performance);
    }

    @Test
    void validatesBothRoutesWithoutQueryingReports() throws Exception {
        for (String path : List.of(REPORT, SUBSCRIPTION_CSV)) {
            mvc.perform(get(path).session(operator()).param("subscriptionFrom", "2026-10-04")
                    .param("subscriptionTo", "2026-10-03")).andExpect(status().isBadRequest());
            mvc.perform(get(path).session(operator()).param("subscriptionFrom", "2026-02-30"))
                    .andExpect(status().isBadRequest());
            mvc.perform(get(path).session(operator()).param("subscriptionAxis", "PAID"))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(management, performance);
    }

    @Test
    void requiresAnOperatorSessionAndPreservesTheFreePlansExport() throws Exception {
        var merchantSession = new MockHttpSession();
        merchantSession.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, 1L);
        mvc.perform(get(SUBSCRIPTION_CSV)).andExpect(redirectedUrl("/backoffice/login"));
        mvc.perform(get(SUBSCRIPTION_CSV).session(merchantSession)).andExpect(redirectedUrl("/backoffice/login"));
        verifyNoInteractions(management, performance);

        when(performance.report(ORDER_DAY, ORDER_DAY))
                .thenReturn(new PlanPerformanceReport(ORDER_DAY, ORDER_DAY, List.of(), List.of(), List.of()));
        mvc.perform(get(REPORT + "/free.csv").session(operator()).param("from", ORDER_DAY.toString())
                        .param("to", ORDER_DAY.toString()).param("subscriptionAxis", "LAST_SYNC")
                        .param("subscriptionFrom", SUBSCRIPTION_DAY.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=lojas-gratuitas.csv"));
        verify(performance).report(ORDER_DAY, ORDER_DAY);
        verifyNoInteractions(management);
    }

    private static ManagementReport report(List<SubscriptionReportRow> rows) {
        return new ManagementReport(0, 0, 0, 0, BigDecimal.ZERO, 0, 0, 0, YearMonth.of(2026, 10),
                Map.of(), Map.of(), Map.of(), rows, Instant.parse("2026-10-03T12:00:00Z"));
    }

    private static SubscriptionReportRow row(long id, String name, String currency, String amount, LocalDate next) {
        var store = new Store();
        store.setStoreId(id);
        store.setStoreName(name);
        store.setBillingAmountCurrency(currency);
        store.setBillingAmountValue(new BigDecimal(amount));
        store.setBillingNextExecution(next);
        return SubscriptionReportRow.from(store, null, null, store.getBillingAmountValue(), ZoneId.of("America/Sao_Paulo"));
    }

    private static MockHttpSession operator() {
        var session = new MockHttpSession();
        backofficeAdmin(session);
        return session;
    }
}
