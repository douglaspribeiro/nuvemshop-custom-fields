package br.com.nuvemcustomfields.controller;

import static br.com.nuvemcustomfields.entity.OrderProductionStatus.State.PENDING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.OrderProductionExportService;
import br.com.nuvemcustomfields.service.OrderProductionService;
import br.com.nuvemcustomfields.service.ReportService;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

class OrderProductionHistoryExportTest {
    private final OrderProductionService production = mock(OrderProductionService.class);
    private final OrderProductionExportService exporter = mock(OrderProductionExportService.class);
    private final AdminStoreService stores = mock(AdminStoreService.class);
    private final MockHttpSession session = new MockHttpSession();
    private final Store store = mock(Store.class);
    private final PersonalizedOrdersExportController controller = new ReleaseFlagFixture().inject(
            new PersonalizedOrdersExportController(stores, mock(ReportService.class), mock(Messages.class), production, exporter));

    @Test
    void pausedProductionAllowsFilteredReadOnlyExportsForTheCurrentUltraStore() throws Exception {
        when(stores.requireCurrentStore(session)).thenReturn(store);
        when(store.getEffectivePlan()).thenReturn(PlanType.PREMIUM_ULTRA);
        var day = LocalDate.of(2026, 6, 1);
        var window = new OrderProductionService.Window(day, day);
        var orders = List.of(new OrderProductionService.Order(null, PENDING, day.atStartOfDay().toInstant(java.time.ZoneOffset.UTC)));
        when(production.list(store, window, PENDING)).thenReturn(orders);
        var selected = List.of(77L);
        var zip = new OrderProductionExportService.PreparedZip(10L, List.of(), 0L);
        when(exporter.prepareZip(store, orders, selected)).thenReturn(zip);

        var csv = new MockHttpServletResponse();
        controller.exportCsv(day.toString(), day.toString(), PENDING.name(), null, session, csv);
        var xlsx = new MockHttpServletResponse();
        controller.exportXlsx(day.toString(), day.toString(), PENDING.name(), session, xlsx);
        var pdf = new MockHttpServletResponse();
        controller.exportPdf(day.toString(), day.toString(), PENDING.name(), session, pdf);
        var archive = new MockHttpServletResponse();
        controller.exportZip(day.toString(), day.toString(), PENDING.name(), selected, session, archive);

        verify(exporter).writeCsv(eq(orders), any());
        verify(exporter).writeXlsx(eq(store), eq(orders), any());
        verify(exporter).writePdf(eq(store), eq(window), eq(PENDING), eq(orders), any());
        verify(exporter).prepareZip(store, orders, selected);
        verify(exporter).streamZip(eq(zip), any());
        assertThat(List.of(csv, xlsx, pdf, archive)).allSatisfy(response ->
                assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store"));
        assertThatThrownBy(() -> controller.updateStatus(77L, PENDING.name(), null, null, null, session,
                new MockHttpServletRequest(), new RedirectAttributesModelMap()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void readOnlyExportsKeepTheUltraPlanRestriction() {
        when(stores.requireCurrentStore(session)).thenReturn(store);
        when(store.getEffectivePlan()).thenReturn(PlanType.FREE);

        assertThatThrownBy(() -> controller.exportCsv("2026-06-01", null, null, null, session, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> controller.exportXlsx(null, null, null, session, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(production, exporter);
    }
}
