package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.PlanPerformanceReport.StoreRow;
import br.com.nuvemcustomfields.dto.StoreSalesCount;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.StoreSalesSync;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.StoreOrderSalesRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.StoreSalesSyncRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlanPerformanceReportServiceTest {
    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final StoreOrderSalesRepository sales = mock(StoreOrderSalesRepository.class);
    private final StoreSalesSyncRepository syncs = mock(StoreSalesSyncRepository.class);
    private final PlanPerformanceReportService service = new PlanPerformanceReportService(stores,
            mock(PersonalizationFieldRepository.class), sales, syncs);

    @Test
    void totalsOnlyVerifiedOrdersAndSeparatesPartialUnknownAndKnownZero() {
        var positive = store(1L, "read_products, write_orders ", "fixture-token");
        var unknown = store(2L, "read_orders", "fixture-token");
        var zero = store(3L, "read_orders", "fixture-token");
        when(stores.findAll()).thenReturn(List.of(positive, unknown, zero));
        when(syncs.findAllById(List.of(1L, 2L, 3L))).thenReturn(List.of(
                state(1L, true, null), state(2L, false, null), state(3L, true, null)));
        var zone = ZoneId.of("America/Sao_Paulo");
        when(sales.summarizeByStore(DAY.atStartOfDay(zone).toInstant(),
                DAY.plusDays(1).atStartOfDay(zone).toInstant()))
                .thenReturn(List.of(new StoreSalesCount(1L, 2, 3), new StoreSalesCount(2L, 4, 9)));

        var report = service.report(DAY, DAY);
        assertThat(report.syncIssues()).isEmpty();
        assertThat(report.freeDetails()).extracting(StoreRow::ordersDisplay)
                .containsExactly("2", "—", "0");
        assertThat(report.freeDetails()).extracting(StoreRow::salesStatus)
                .containsExactly("Com pedidos", "Histórico incompleto", "Sem pedidos no período");
        var plan = report.plans().stream().filter(row -> row.plan() == PlanType.FREE).findFirst().orElseThrow();
        assertThat(plan.ordersDisplay()).isEqualTo("2 (parcial)");
        assertThat(plan.itemsDisplay()).isEqualTo("3 (parcial)");
        assertThat(plan.sellingRate()).isNull();
    }

    @Test
    void reportsMissingTokenBeforeScopeAndScopeBeforeStoredFailure() {
        var noToken = store(1L, null, " ");
        var noScope = store(2L, "read_products", "fixture-token");
        var auth = store(3L, "write_orders", "fixture-token");
        var legacy = store(4L, "read_orders", "fixture-token");
        when(stores.findAll()).thenReturn(List.of(noToken, noScope, auth, legacy));
        when(syncs.findAllById(List.of(1L, 2L, 3L, 4L))).thenReturn(List.of(
                state(1L, true, "AUTH_REQUIRED"), state(2L, true, "AUTH_REQUIRED"),
                state(3L, true, "AUTH_REQUIRED"), state(4L, true, "Unauthorized")));

        var report = service.report(DAY, DAY);
        assertThat(report.syncIssues()).extracting(StoreRow::syncIssue).containsExactly(
                "Reconectar loja: token ausente", "Permissão de leitura de pedidos ausente",
                "Reconectar loja: token recusado pela Nuvemshop", "Reconectar loja: token recusado pela Nuvemshop");
        assertThat(report.freeDetails()).extracting(StoreRow::ordersDisplay).containsOnly("—");
    }

    private static Store store(long id, String scope, String token) {
        var store = new Store();
        store.setStoreId(id);
        store.setPlan(PlanType.FREE);
        store.setScope(scope);
        store.setAccessToken(token);
        return store;
    }

    private static StoreSalesSync state(long id, boolean complete, String error) {
        var state = new StoreSalesSync(id);
        state.setComplete(complete);
        state.setLastError(error);
        return state;
    }
}
