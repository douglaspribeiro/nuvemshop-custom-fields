package br.com.nuvemcustomfields.service;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class BuyerUploadOrdersReprocessTest {
    @Test
    void bindsCartAttachmentOnlyToTheAuthoritativeStoreOrderAndLine() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var ledger = mock(BuyerUploadLedger.class);
        var orders = new BuyerUploadOrders(mock(NuvemshopApiClient.class), mock(StoreRepository.class), ledger, jdbc);
        String file = "00000000-0000-4000-8000-000000000001";
        Instant created = Instant.now().minusSeconds(3600);
        var order = new ObjectMapper().readTree("""
                {"id":101,"created_at":"%s","products":[
                  {"id":8580000801,"product_id":5,"properties":{"Arte":"NCF-FILE:%s"}},
                  {"id":8580000802,"product_id":5,"properties":{"Arte":"NCF-FILE:%s"}}
                ]}
                """.formatted(created, file, file));
        when(jdbc.queryForList(contains("select id from buyer_uploads"), eq(String.class), eq(file), eq(10L), eq(5L)))
                .thenReturn(List.of(file));
        when(jdbc.queryForList(contains("state='CART' or (state='ORDERED' and order_id=? and order_item_id=?)"),
                eq(Long.class), eq(file), eq(10L), eq(5L), eq(101L), eq(8580000801L)))
                .thenReturn(List.of(7L));

        orders.reprocess(10L, order);
        orders.reprocess(11L, order);

        verify(ledger).confirmOrder(10L, file, 5L, 7L, 101L, 8580000801L, created);
        verifyNoMoreInteractions(ledger);
    }
}
