package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.testsupport.TestRestClients;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OrderProductionPaginationTest {
    @Test
    void retainsOrdersWhenAFullLastPageIsFollowedByLastPage404() {
        var builder = TestRestClients.jackson2Builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var properties = mock(NuvemshopProperties.class);
        when(properties.apiBaseUrl()).thenReturn("https://api.example.test");
        var api = new NuvemshopApiClient(properties, builder);

        var page = new ObjectMapper().createArrayNode();
        for (int id = 1; id <= 100; id++) {
            page.addObject().put("id", id).put("created_at", "2026-11-29T12:00:00Z");
        }
        server.expect(queryParam("page", "1"))
                .andRespond(withSuccess(page.toString(), MediaType.APPLICATION_JSON));
        server.expect(queryParam("page", "2"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"description\":\"Last page is 1\"}"));

        var store = new Store();
        store.setStoreId(55L);
        store.setPlan(PlanType.PREMIUM_ULTRA);
        store.setScope("read_orders");
        store.setAccessToken("synthetic");
        var reports = mock(ReportService.class);
        var row = new PersonalizedOrderSummary(1L, "1", "2026-11-29T12:00:00Z", List.of());
        when(reports.personalizedOrders(eq(store), any(), eq(false))).thenReturn(List.of(row));
        var service = new OrderProductionService(api, reports, mock(JdbcTemplate.class), null, null);
        var window = OrderProductionService.Window.resolve(null, null, LocalDate.of(2026, 11, 29));

        assertThat(service.list(store, window, null)).hasSize(1);
        server.verify();
    }
}
