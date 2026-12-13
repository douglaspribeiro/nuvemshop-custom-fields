package br.com.nuvemcustomfields.service;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Property;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

class ProductionItemServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final ReportService reports = mock(ReportService.class);
    private final NuvemshopApiClient api = mock(NuvemshopApiClient.class);
    private final BuyerUploadOrders attachments = mock(BuyerUploadOrders.class);
    private final ProductionAccessService access = mock(ProductionAccessService.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final Store store = new Store();
    private final NuvemshopProperties properties = mock(NuvemshopProperties.class);
    private final ProductionMediaService media = new ProductionMediaService(jdbc, mock(OptionImageStorage.class), properties);
    private final ReleaseFlagFixture release = new ReleaseFlagFixture(ULTRA_PRODUCTION);
    private final LivePreviewPurchases compositions = mock(LivePreviewPurchases.class);
    private final ProductionItemService service = release.inject(new ProductionItemService(jdbc, stores,
            new TransactionTemplate(manager), reports, json, api, access, media, attachments, compositions));
    private final List<Object[]> inserts = new ArrayList<>();

    @BeforeEach
    void setup() {
        store.setStoreId(10L);
        store.setPlan(PlanType.PREMIUM_ULTRA);
        when(stores.findActiveByStoreIdForUpdate(10L)).thenReturn(Optional.of(store));
        when(manager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(jdbc.update(contains("insert into production_items"), any(Object[].class))).thenAnswer(inv -> {
            inserts.add(inv.getRawArguments().length == 2 && inv.getRawArguments()[1] instanceof Object[] parameters
                    ? parameters : List.of(inv.getArguments()).subList(1, inv.getArguments().length).toArray());
            return 1;
        });
        when(reports.personalizedOrders(eq(store), any(), eq(false))).thenAnswer(inv -> {
            JsonNode order = ((JsonNode) inv.getArgument(1)).get(0);
            List<PersonalizedOrderSummary.Item> result = new ArrayList<>();
            for (var item : order.path("products")) {
                var answer = item.path("properties").path("Nome").asText();
                result.add(new PersonalizedOrderSummary.Item(result.size() + 1, "5", "Caneca", null,
                        item.path("quantity").asInt(), List.of("Nome: " + answer), List.of(),
                        List.of(new Property("Nome", answer, List.of()))));
            }
            return List.of(new PersonalizedOrderSummary(100L, "9", "2026-11-30", result));
        });
    }

    @Test
    void disabledProductionStillReconcilesAndRetainsPreviouslyConfirmedArtwork() throws Exception {
        String artifact = "00000000-0000-4000-8000-000000000001";
        var order = order("open", "2026-11-30T14:00:00Z", """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,
                 "properties":{"Nome":"Ana","_ncf_composition_v1":"NCF-FILE:%s"}},
                {"id":802,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Eva"}}
                """.formatted(artifact));
        when(jdbc.queryForList(contains("select id from live_preview_purchases"), eq(String.class),
                eq(10L), eq(100L), eq(801L), eq(artifact))).thenReturn(List.of(artifact));

        release.set(ULTRA_PRODUCTION, false);
        service.synchronize(store, order);

        verify(compositions).reconcile(eq(10L), eq(100L), eq(order), any(Instant.class));
        assertThat(inserts).hasSize(1);
        assertThat(inserts.getFirst()[2]).isEqualTo(801L);
        assertThat(inserts.getFirst()[6].toString()).contains(artifact);

        release.set(ULTRA_PRODUCTION, true);
        inserts.clear();
        service.synchronize(store, order);
        assertThat(inserts).extracting(values -> values[2]).containsExactly(801L, 802L);
    }

    @Test
    void refreshReconcilesAttachmentsBeforeTakingTheProductionSnapshot() throws Exception {
        store.setScope("read_orders");
        var window = OrderProductionService.Window.resolve(null, null, LocalDate.of(2026, 11, 30));
        var order = order("open", "2026-11-30T14:00:00Z", """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Ana"}}
                """);
        when(api.listOrdersForSales(store, 1, 100, window.start().minusSeconds(1), window.end(), null, null))
                .thenReturn(json.createArrayNode().add(order));

        service.refresh(store, window);

        var calls = inOrder(attachments, reports);
        calls.verify(attachments).reprocess(10L, order);
        calls.verify(reports).personalizedOrders(store, json.createArrayNode().add(order), false);
        assertThat(inserts).hasSize(1);
    }

    @Test
    void importsIdenticalVariantsByLineIdAndKeepsEachAnswer() throws Exception {
        service.synchronize(store, order("open", "2026-11-30T11:00:00Z", """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Ána"}},
                {"id":802,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Bia"}}
                """));

        assertThat(inserts).hasSize(2);
        assertThat(inserts.get(0)[2]).isEqualTo(801L);
        assertThat(inserts.get(1)[2]).isEqualTo(802L);
        assertThat(json.readTree((String) inserts.get(0)[6]).path("fields").get(0).path("value").asText()).isEqualTo("Ána");
        assertThat(json.readTree((String) inserts.get(1)[6]).path("fields").get(0).path("value").asText()).isEqualTo("Bia");
    }

    @Test
    void reprocessingAvoidsDuplicateAndRemovesNeitherSnapshotNorManualState() throws Exception {
        String line = """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Ana"}}
                """;
        service.synchronize(store, order("open", "2026-11-30T11:00:00Z", line));
        existing(inserts.getFirst(), "IN_PRODUCTION", 4L);
        clearInvocations(jdbc);

        service.synchronize(store, order("open", "2026-11-30T11:00:00Z", line));
        verify(jdbc, never()).update(anyString(), any(Object[].class));

        service.synchronize(store, order("cancelled", "2026-11-30T12:00:00Z", line));
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), eq(Timestamp.from(Instant.parse("2026-11-30T12:00:00Z"))),
                eq(inserts.getFirst()[5]), eq(inserts.getFirst()[6]), eq("CANCELLED"), eq(5L), eq(10L), eq(100L), eq(801L));
        assertThat(sql.getValue()).contains("current_snapshot").doesNotContain("set state", "notes", "due_date");
        assertThat(inserts).hasSize(1);
    }

    @Test
    void oldPlatformEventCannotReplaceANewerRecord() throws Exception {
        String line = """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Ana"}}
                """;
        service.synchronize(store, order("open", "2026-11-30T12:00:00Z", line));
        existing(inserts.getFirst(), "READY", 2L);
        clearInvocations(jdbc);

        service.synchronize(store, order("cancelled", "2026-11-30T11:00:00Z", line));

        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void duplicatePlatformLineRejectsTheWholeOrder() throws Exception {
        assertThatThrownBy(() -> service.synchronize(store, order("open", "2026-11-30T11:00:00Z", """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Ana"}},
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Bia"}}
                """))).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThat(inserts).isEmpty();
    }

    @Test
    void writesCannotUseAnActorFromAnotherStore() {
        var other = new Store();
        other.setStoreId(20L);
        when(access.require("actor")).thenReturn(new ProductionAccessService.Access(null, other));

        assertThatThrownBy(() -> service.update(store, Map.of(new ProductionItemService.Key(100, 801), 0L),
                ProductionItemService.State.READY, null, null, null, false, false, "actor"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void requiresMatchingRevisionInBulk() throws Exception {
        service.synchronize(store, order("open", "2026-11-30T11:00:00Z", """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,"properties":{"Nome":"Ana"}}
                """));
        existing(inserts.getFirst(), "PENDING", 4L);
        when(access.require("actor")).thenReturn(new ProductionAccessService.Access(null, store));
        clearInvocations(jdbc);

        assertThatThrownBy(() -> service.update(store, Map.of(new ProductionItemService.Key(100, 801), 3L),
                ProductionItemService.State.READY, null, null, null, false, false, "actor"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void countsOneCurrentCompositionWithOrWithoutOriginals() throws Exception {
        var window = OrderProductionService.Window.resolve(null, null, LocalDate.of(2026, 11, 30));
        var sql = ArgumentCaptor.forClass(String.class);
        var compositionOnly = mock(ResultSet.class);
        when(compositionOnly.getLong(1)).thenReturn(100L);
        when(compositionOnly.getLong(2)).thenReturn(801L);
        when(compositionOnly.getInt(3)).thenReturn(1);
        var compositionWithOriginals = mock(ResultSet.class);
        when(compositionWithOriginals.getLong(1)).thenReturn(100L);
        when(compositionWithOriginals.getLong(2)).thenReturn(802L);
        when(compositionWithOriginals.getInt(3)).thenReturn(3);
        org.mockito.Mockito.doAnswer(call -> {
            RowCallbackHandler rows = call.getArgument(1);
            rows.processRow(compositionOnly);
            rows.processRow(compositionWithOriginals);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), eq(10L),
                eq(Timestamp.from(window.start())), eq(Timestamp.from(window.end())));

        assertThat(service.fileCounts(store, window)).containsExactlyInAnyOrderEntriesOf(Map.of(
                new ProductionItemService.Key(100L, 801L), 1, new ProductionItemService.Key(100L, 802L), 3));
        verify(jdbc).query(sql.capture(), any(RowCallbackHandler.class), eq(10L),
                eq(Timestamp.from(window.start())), eq(Timestamp.from(window.end())));
        assertThat(sql.getValue()).contains("count(u.id)+count(distinct c.id)",
                "left join live_preview_purchases c on c.store_id=p.store_id and c.order_id=p.order_id and c.item_id=p.item_id",
                "c.expires_at>current_timestamp(6)", "u.state='ORDERED' and u.expires_at>current_timestamp(6)");
    }

    @Test
    void historyOperationsFitTheMigrationColumn() throws Exception {
        String migration = new ClassPathResource("db/migration/V114__production_items.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        var operationColumn = Pattern.compile(
                "CREATE TABLE production_item_history\\s*\\([^;]*?\\boperation\\s+VARCHAR\\((\\d+)\\)",
                Pattern.CASE_INSENSITIVE).matcher(migration);
        assertThat(operationColumn.find()).as("production_item_history.operation in V104").isTrue();
        int columnWidth = Integer.parseInt(operationColumn.group(1));

        assertThat(ProductionItemService.Operation.values()).allSatisfy(operation ->
                assertThat(operation.name()).hasSizeLessThanOrEqualTo(columnWidth));
    }

    @Test
    @SuppressWarnings("unchecked")
    void lateConfirmedCompositionChangesRevisionAndInvalidatesAnEarlierSelection() throws Exception {
        String artifact = "00000000-0000-4000-8000-000000000001";
        var order = order("open", "2026-11-30T14:00:00Z", """
                {"id":801,"product_id":5,"variant_id":20,"quantity":1,
                 "properties":{"Nome":"Ana","_ncf_composition_v1":"NCF-FILE:%s"}}
                """.formatted(artifact));
        service.synchronize(store, order);
        ResultSet stored = existing(inserts.getFirst(), "READY", 4L);
        when(jdbc.query(contains("from production_items where store_id=? and order_created_at>=?"),
                any(RowMapper.class), any(Object[].class)))
                .thenAnswer(inv -> List.of(((RowMapper<?>) inv.getArgument(1)).mapRow(stored, 0)));
        var exports = new ProductionItemExportService(service, json, properties, mock(ProductionItemPrintService.class));
        var window = OrderProductionService.Window.resolve(null, null, LocalDate.of(2026, 11, 30));
        var filter = new ProductionItemService.Filter("", "", "", null);
        var key = new ProductionItemService.Key(100, 801);
        var preview = exports.select(store, window, filter, Map.of(key, 4L));
        assertThat(preview.items().getFirst().current().composition()).isNull();

        when(jdbc.queryForList(contains("u.order_item_id=c.item_id"), eq(String.class),
                eq(10L), eq(100L), eq(801L), eq(artifact))).thenReturn(List.of(artifact));
        service.synchronize(store, order);

        var current = ArgumentCaptor.forClass(String.class);
        var revision = ArgumentCaptor.forClass(Long.class);
        verify(jdbc).update(contains("set source_updated_at=?,current_snapshot=?,revision=?"),
                eq((Timestamp) inserts.getFirst()[4]), current.capture(), revision.capture(), eq(10L), eq(100L), eq(801L));
        assertThat(revision.getValue()).isEqualTo(5L);
        verify(jdbc).update(contains("insert into production_item_history"),
                eq(10L), eq(100L), eq(801L), eq(5L), any(Timestamp.class), eq("Nuvemshop"),
                eq("COMPOSITION_LINKED"), eq("{}"));
        when(stored.getString("current_snapshot")).thenReturn(current.getValue());
        when(stored.getLong("revision")).thenReturn(revision.getValue());

        assertThatThrownBy(() -> exports.select(store, window, filter, Map.of(key, 4L)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        var updated = exports.select(store, window, filter, Map.of(key, 5L)).items().getFirst();
        assertThat(updated.productionSnapshot().composition()).isEqualTo(artifact);
        assertThat(updated.productionSnapshot()).usingRecursiveComparison().ignoringFields("composition")
                .isEqualTo(preview.items().getFirst().current());
        assertThat(updated.snapshot().composition()).isNull();
        assertThat(updated.work().state()).isEqualTo(ProductionItemService.State.READY);

        clearInvocations(jdbc);
        service.synchronize(store, order);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @SuppressWarnings("unchecked")
    private ResultSet existing(Object[] params, String state, long revision) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("order_id")).thenReturn(100L);
        when(rs.getLong("item_id")).thenReturn(801L);
        when(rs.getTimestamp("order_created_at")).thenReturn((Timestamp) params[3]);
        when(rs.getTimestamp("source_updated_at")).thenReturn((Timestamp) params[4]);
        when(rs.getString("source_signature")).thenReturn((String) params[5]);
        when(rs.getString("snapshot")).thenReturn((String) params[6]);
        when(rs.getString("current_snapshot")).thenReturn((String) params[6]);
        when(rs.getString("review")).thenReturn("NONE");
        when(rs.getString("state")).thenReturn(state);
        when(rs.getString("priority")).thenReturn("NORMAL");
        when(rs.getString("notes")).thenReturn("observação original");
        when(rs.getLong("revision")).thenReturn(revision);
        when(jdbc.query(contains("from production_items where store_id=? and order_id=?"), any(RowMapper.class),
                any(Object[].class))).thenAnswer(inv -> List.of(((RowMapper<?>) inv.getArgument(1)).mapRow(rs, 0)));
        return rs;
    }

    private JsonNode order(String status, String updated, String lines) throws Exception {
        return json.readTree("""
                {"id":100,"number":9,"created_at":"2026-11-30T10:00:00-0300","updated_at":"%s",
                 "status":"%s","products":[%s]}
                """.formatted(updated, status, lines));
    }
}
