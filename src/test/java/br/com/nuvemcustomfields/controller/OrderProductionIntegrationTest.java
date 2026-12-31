package br.com.nuvemcustomfields.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.dto.FieldForm;
import br.com.nuvemcustomfields.entity.BuyerStorageProvider;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.BuyerFileStorage;
import br.com.nuvemcustomfields.service.BuyerUploadOrders;
import br.com.nuvemcustomfields.service.BuyerUploadService;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.OrderProductionService;
import br.com.nuvemcustomfields.service.PersonalizationAdminService;
import br.com.nuvemcustomfields.service.StoreDataErasureService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "buyer-uploads.cleanup-delay-ms=10000000",
        "buyer-uploads.reconcile-delay-ms=10000000"
})
@AutoConfigureMockMvc
class OrderProductionIntegrationTest {

    private static final AtomicLong STORE_SEQ = new AtomicLong(998100);
    private static final long PRODUCT_ID = 7001L;

    @Autowired MockMvc mvc;
    @Autowired StoreRepository stores;
    @Autowired PersonalizationAdminService admin;
    @Autowired PersonalizationFieldRepository fields;
    @Autowired BuyerUploadService uploads;
    @Autowired BuyerUploadOrders uploadOrders;
    @Autowired StoreDataErasureService erasure;
    @Autowired JdbcTemplate jdbc;
    @Autowired br.com.nuvemcustomfields.repository.FeatureFlagRepository featureFlags;
    @Autowired ObjectMapper json;

    @MockitoBean NuvemshopApiClient api;
    @MockitoBean BuyerFileStorage storage;

    private final Map<String, byte[]> storedObjects = new HashMap<>();

    @BeforeEach
    void initStorage() {
        var flag = new br.com.nuvemcustomfields.entity.FeatureFlag();
        flag.setKey(br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.ULTRA_PRODUCTION.key());
        flag.setEnabled(true);
        featureFlags.saveAndFlush(flag);
        storedObjects.clear();
        when(storage.forStore(anyLong())).thenReturn(storage);
        when(storage.forProvider(any())).thenReturn(storage);
        when(storage.provider()).thenReturn(BuyerStorageProvider.AWS_S3);
        when(storage.enabled()).thenReturn(true);
        when(storage.bucket()).thenReturn("prod-test-bucket");
        when(storage.key(anyLong(), anyString())).thenAnswer(a -> "test/" + a.getArgument(0) + "/" + a.getArgument(1));
        doAnswer(a -> {
            storedObjects.put(a.getArgument(1), a.getArgument(2));
            return null;
        }).when(storage).put(anyString(), anyString(), any(), anyString());
        when(storage.read(anyString(), anyString())).thenAnswer(a -> new ByteArrayInputStream(storedObjects.get(a.getArgument(1))));
        doAnswer(a -> {
            storedObjects.remove(a.getArgument(1));
            return null;
        }).when(storage).delete(anyString(), anyString());
    }

    private Store createStore(PlanType plan, String country) {
        long id = STORE_SEQ.incrementAndGet();
        var store = new Store();
        store.setStoreId(id);
        store.setAccessToken("tok-" + id);
        store.setStoreName(country.equals("BR") ? "Ateliê Produção" : "Taller Producción");
        store.setStoreCountryCode(country);
        store.setScope("read_products,read_orders");
        store.setPlan(plan);
        stores.saveAndFlush(store);
        admin.ensureRule(id, PRODUCT_ID, "Caneca Personalizada");
        var textField = new FieldForm();
        textField.setLabel("Nome");
        textField.setFieldType(FieldType.TEXT);
        admin.addField(id, PRODUCT_ID, textField);
        if (plan == PlanType.PREMIUM_PLUS || plan == PlanType.PREMIUM_ULTRA) {
            var fileField = new FieldForm();
            fileField.setLabel("Arte");
            fileField.setFieldType(FieldType.FILE_UPLOAD);
            fileField.setMaxFiles(plan == PlanType.PREMIUM_ULTRA ? 3 : 1);
            admin.addField(id, PRODUCT_ID, fileField);
        }
        return store;
    }

    private MockHttpSession sessionFor(Store store) {
        var session = new MockHttpSession();
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, store.getStoreId());
        return session;
    }

    private ObjectNode buildOrder(long id, String number, Instant createdAt, String nameValue) {
        ObjectNode order = json.createObjectNode();
        order.put("id", id);
        order.put("number", number);
        order.put("created_at", createdAt.toString());
        ObjectNode item = order.putArray("products").addObject();
        item.put("id", id * 10 + 1);
        item.put("product_id", PRODUCT_ID);
        item.put("name", "Caneca Personalizada");
        item.put("quantity", 2);
        ArrayNode props = item.putArray("properties");
        props.addObject().put("name", "Nome").put("value", nameValue);
        return order;
    }

    private static String ariaLabel(String label) {
        return "aria-label=\"" + label + "\"";
    }

    private static MockMultipartFile pngFile(String fileName, int color) throws Exception {
        var img = new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, color);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return new MockMultipartFile("file", fileName, "image/png", out.toByteArray());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FREE", "PREMIUM", "PREMIUM_PLUS"})
    void blocksUltraProductionFeaturesForLowerPlansWhileKeepingLegacyDashboardAndCsv(String planName) throws Exception {
        var store = createStore(PlanType.valueOf(planName), "BR");
        var session = sessionFor(store);
        var order = buildOrder(100L, "100", Instant.now(), "Ana");
        when(api.listRecentOrders(any())).thenReturn(json.createArrayNode().add(order));

        String html = mvc.perform(get("/admin/dashboard").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("production-upgrade-card", "href=\"/admin/billing\"")
                .doesNotContain("/admin/dashboard/export.xlsx", "/admin/dashboard/export.pdf", "/admin/dashboard/export-files.zip");

        String legacyCsv = mvc.perform(get("/admin/dashboard/export.csv").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(legacyCsv).contains("\"100\"", "\"Ana\"").doesNotContain("Status de produção");

        String today = LocalDate.now(OrderProductionService.PRODUCTION_ZONE).toString();
        mvc.perform(get("/admin/dashboard/export.csv").param("from", today).session(session))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/dashboard/export.xlsx").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Este recurso de operação de produção está disponível apenas no plano Ultra."));
        mvc.perform(get("/admin/dashboard/export.pdf").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/dashboard/export-files.zip").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/dashboard/orders/100/status").param("status", "IN_PRODUCTION").session(session))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "AR"})
    void distinguishesEmptyProductionWindowFromOrderApiFailure(String country) throws Exception {
        var session = sessionFor(createStore(PlanType.PREMIUM_ULTRA, country));
        boolean portuguese = country.equals("BR");
        when(api.listOrdersForSales(any(), eq(1), eq(100), any(), any(), isNull(), isNull()))
                .thenReturn(json.createArrayNode(), json.createObjectNode());

        String empty = mvc.perform(get("/admin/dashboard").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String emptyMessage = portuguese ? "Nenhum pedido personalizado encontrado" : "No se encontraron pedidos personalizados";
        assertThat(empty).contains(emptyMessage).doesNotContain("/admin/dashboard/export.xlsx");

        String unavailable = mvc.perform(get("/admin/dashboard").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(unavailable).contains(portuguese ? "Não foi possível consultar os pedidos" : "No pudimos consultar los pedidos")
                .doesNotContain(emptyMessage, "/admin/dashboard/export.xlsx");
    }

    @Test
    void ultraCsvPaginatesBeyond50OrdersIncludesStatusAndNeutralizesFormulas() throws Exception {
        var store = createStore(PlanType.PREMIUM_ULTRA, "BR");
        var session = sessionFor(store);
        Instant now = Instant.now();

        ArrayNode page1 = json.createArrayNode();
        for (int i = 1; i <= 100; i++) {
            page1.add(buildOrder(1000L + i, String.valueOf(1000 + i), now.minusSeconds(i * 60L),
                    i == 1 ? "=1+1" : "Cliente " + i));
        }
        ArrayNode page2 = json.createArrayNode();
        for (int i = 101; i <= 125; i++) {
            page2.add(buildOrder(1000L + i, String.valueOf(1000 + i), now.minusSeconds(i * 60L), "Cliente " + i));
        }

        when(api.listOrdersForSales(any(), eq(1), eq(100), any(), any(), isNull(), isNull())).thenReturn(page1);
        when(api.listOrdersForSales(any(), eq(2), eq(100), any(), any(), isNull(), isNull())).thenReturn(page2);

        String csv = mvc.perform(get("/admin/dashboard/export.csv").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(126); // 1 header + 125 orders
        assertThat(csv).startsWith("\uFEFF\"Pedido\"")
                .contains("\"Status de produção\"", "\"Pendente\"", "\"'=1+1\"", "\"1125\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "AR"})
    void updatesProductionStatusFiltersDashboardAndRendersLocalizedUi(String country) throws Exception {
        var store = createStore(PlanType.PREMIUM_ULTRA, country);
        var session = sessionFor(store);
        Instant now = Instant.now();
        var order1 = buildOrder(501L, "501", now, "Maria");
        var order2 = buildOrder(502L, "502", now.minusSeconds(120), "Carlos");

        when(api.listOrdersForSales(any(), eq(1), eq(100), any(), any(), isNull(), isNull()))
                .thenReturn(json.createArrayNode().add(order1).add(order2));
        when(api.getOrder(any(), eq(501L))).thenReturn(order1);
        when(api.getOrder(any(), eq(502L))).thenReturn(order2);

        // Quick AJAX status update -> IN_PRODUCTION
        mvc.perform(post("/admin/dashboard/orders/501/status")
                        .param("status", "IN_PRODUCTION")
                        .header("Accept", MediaType.APPLICATION_JSON_VALUE)
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(501))
                .andExpect(jsonPath("$.status").value("IN_PRODUCTION"))
                .andExpect(jsonPath("$.label").value(country.equals("BR") ? "Em produção" : "En producción"));

        // Form POST status update -> PRODUCED
        mvc.perform(post("/admin/dashboard/orders/502/status")
                        .param("status", "PRODUCED")
                        .param("filterStatus", "PRODUCED")
                        .session(session))
                .andExpect(status().isFound())
                .andExpect(redirectedUrlPattern("/admin/dashboard*status=PRODUCED*"));

        // Filter dashboard by PRODUCED
        String filteredHtml = mvc.perform(get("/admin/dashboard").param("status", "PRODUCED").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(filteredHtml).doesNotContain("??")
                .contains("Pedido #502", country.equals("BR") ? "Produzido" : "Producido")
                .doesNotContain("Pedido #501");
        assertThat(filteredHtml).contains(country.equals("BR") ? "Folha de produção (PDF)" : "Hoja de producción (PDF)");
        assertThat(filteredHtml).contains(country.equals("BR") ? "lang=\"pt\"" : "lang=\"es\"");

        // Reject window > 90 days on exports
        LocalDate today = LocalDate.now(OrderProductionService.PRODUCTION_ZONE);
        mvc.perform(get("/admin/dashboard/export.xlsx")
                        .param("from", today.minusDays(91).toString())
                        .param("to", today.toString())
                        .session(session))
                .andExpect(status().isBadRequest());

        // Erase store cleans up order_production_status
        assertThat(jdbc.queryForObject("select count(*) from order_production_status where store_id=?",
                Long.class, store.getStoreId())).isEqualTo(2L);
        erasure.erase(store.getStoreId());
        assertThat(jdbc.queryForObject("select count(*) from order_production_status where store_id=?",
                Long.class, store.getStoreId())).isEqualTo(0L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "AR"})
    void exportsValidXlsxAndPrintablePdfWithStatusFormulasAndFiles(String country) throws Exception {
        var store = createStore(PlanType.PREMIUM_ULTRA, country);
        var session = sessionFor(store);
        long fileFieldId = fields.findWithRuleByStoreId(store.getStoreId()).stream()
                .filter(f -> f.getFieldType() == FieldType.FILE_UPLOAD).findFirst().orElseThrow().getId();

        String token = uploads.session(store.getStoreId());
        var uploaded = uploads.upload(store.getStoreId(), PRODUCT_ID, fileFieldId, token, UUID.randomUUID().toString(),
                pngFile("logo-cliente.png", 0x112233));
        uploads.cart(store.getStoreId(), token, uploaded.id());

        Instant now = Instant.now();
        ObjectNode order = buildOrder(701L, "701", now, "=HYPERLINK(\"http://bad\") 🎨");
        ((ArrayNode) order.path("products").get(0).path("properties"))
                .addObject().put("name", "_ncf_file_" + fileFieldId).put("value", uploaded.reference());
        when(api.getOrder(any(), eq(701L))).thenReturn(order);
        uploadOrders.order(store.getStoreId(), 701L);

        when(api.listOrdersForSales(any(), eq(1), eq(100), any(), any(), isNull(), isNull()))
                .thenReturn(json.createArrayNode().add(order));

        // Update status to IN_PRODUCTION
        mvc.perform(post("/admin/dashboard/orders/701/status")
                        .param("status", "IN_PRODUCTION")
                        .header("Accept", MediaType.APPLICATION_JSON_VALUE)
                        .session(session))
                .andExpect(status().isOk());

        // Verify XLSX
        byte[] xlsxBytes = mvc.perform(get("/admin/dashboard/export.xlsx").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getSheetName()).isEqualTo(country.equals("BR") ? "Produção" : "Producción");
            assertThat(sheet.getRow(0).getCell(2).getStringCellValue())
                    .isEqualTo(country.equals("BR") ? "Status de produção" : "Estado de producción");
            assertThat(sheet.getRow(0).getCell(9).getStringCellValue())
                    .isEqualTo(country.equals("BR") ? "Arquivos" : "Archivos");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("701");
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue())
                    .isEqualTo(country.equals("BR") ? "Em produção" : "En producción");
            assertThat(sheet.getRow(1).getCell(6).getNumericCellValue()).isEqualTo(2.0);
            assertThat(sheet.getRow(1).getCell(8).getStringCellValue()).startsWith("'=HYPERLINK");
            assertThat(sheet.getRow(2).getCell(8).getStringCellValue()).contains("logo-cliente.png");
            assertThat(sheet.getRow(2).getCell(9).getStringCellValue())
                    .contains("logo-cliente.png", "/admin/buyer-uploads/" + uploaded.id() + "/download");
        }

        // Verify PDF
        byte[] pdfBytes = mvc.perform(get("/admin/dashboard/export.pdf").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var document = Loader.loadPDF(pdfBytes)) {
            assertThat(document.getNumberOfPages()).isGreaterThanOrEqualTo(1);
            String text = new PDFTextStripper().getText(document);
            assertThat(text).contains(country.equals("BR") ? "Folha de produção" : "Hoja de producción")
                    .contains("Pedido #701")
                    .contains(country.equals("BR") ? "Em produção" : "En producción")
                    .contains("Caneca Personalizada")
                    .contains("logo-cliente.png")
                    .contains("Página 1 de 1");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BR", "AR"})
    void streamsMultiTenantSafeZipOrganizedByOrderFolderWithSelectionFilter(String country) throws Exception {
        var storeA = createStore(PlanType.PREMIUM_ULTRA, country);
        var storeB = createStore(PlanType.PREMIUM_ULTRA, "BR");
        var sessionA = sessionFor(storeA);

        long fieldA = fields.findWithRuleByStoreId(storeA.getStoreId()).stream()
                .filter(f -> f.getFieldType() == FieldType.FILE_UPLOAD).findFirst().orElseThrow().getId();
        long fieldB = fields.findWithRuleByStoreId(storeB.getStoreId()).stream()
                .filter(f -> f.getFieldType() == FieldType.FILE_UPLOAD).findFirst().orElseThrow().getId();

        String tokenA = uploads.session(storeA.getStoreId());
        var f1 = uploads.upload(storeA.getStoreId(), PRODUCT_ID, fieldA, tokenA, UUID.randomUUID().toString(),
                pngFile("../../arte.png", 0xFF0000));
        var f2 = uploads.upload(storeA.getStoreId(), PRODUCT_ID, fieldA, tokenA, UUID.randomUUID().toString(),
                pngFile("arte.png", 0x00FF00));
        var f3 = uploads.upload(storeA.getStoreId(), PRODUCT_ID, fieldA, tokenA, UUID.randomUUID().toString(),
                pngFile("verso.png", 0x0000FF));
        for (var f : java.util.List.of(f1, f2, f3)) {
            uploads.cart(storeA.getStoreId(), tokenA, f.id());
        }

        // Another tenant's upload that must NEVER leak into Store A's zip
        String tokenB = uploads.session(storeB.getStoreId());
        var foreignFile = uploads.upload(storeB.getStoreId(), PRODUCT_ID, fieldB, tokenB, UUID.randomUUID().toString(),
                pngFile("segredo-loja-b.png", 0xABCDEF));
        uploads.cart(storeB.getStoreId(), tokenB, foreignFile.id());
        ObjectNode foreignOrder = buildOrder(999L, "999", Instant.now(), "Outro");
        ((ArrayNode) foreignOrder.path("products").get(0).path("properties"))
                .addObject().put("name", "_ncf_file_" + fieldB).put("value", foreignFile.reference());
        when(api.getOrder(any(), eq(999L))).thenReturn(foreignOrder);
        uploadOrders.order(storeB.getStoreId(), 999L);

        Instant now = Instant.now();
        ObjectNode order1 = buildOrder(801L, "801", now, "João");
        // Include foreign file reference in Store A's order properties to test multi-tenant isolation!
        ((ArrayNode) order1.path("products").get(0).path("properties"))
                .addObject().put("name", "_ncf_file_" + fieldA)
                .put("value", f1.reference() + "; " + f2.reference() + "; " + foreignFile.reference());
        ObjectNode order2 = buildOrder(802L, "802", now.minusSeconds(60), "Paula");
        ((ArrayNode) order2.path("products").get(0).path("properties"))
                .addObject().put("name", "_ncf_file_" + fieldA).put("value", f3.reference());

        when(api.getOrder(any(), eq(801L))).thenReturn(order1);
        when(api.getOrder(any(), eq(802L))).thenReturn(order2);
        uploadOrders.order(storeA.getStoreId(), 801L);
        uploadOrders.order(storeA.getStoreId(), 802L);

        when(api.listOrdersForSales(any(), eq(1), eq(100), any(), any(), isNull(), isNull()))
                .thenReturn(json.createArrayNode().add(order1).add(order2));

        String dashboard = mvc.perform(get("/admin/dashboard").session(sessionA))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        boolean portuguese = country.equals("BR");
        for (int orderNumber : new int[]{801, 802}) {
            assertThat(dashboard).contains(
                    ariaLabel((portuguese ? "Status de produção do pedido #" : "Estado de producción del pedido #") + orderNumber),
                    ariaLabel((portuguese ? "Atualizar status do pedido #" : "Actualizar estado del pedido #") + orderNumber),
                    ariaLabel(portuguese ? "Selecionar pedido #" + orderNumber + " para download em lote"
                            : "Seleccionar pedido #" + orderNumber + " para descarga en lote"));
        }

        // Full ZIP across both orders
        var result = mvc.perform(get("/admin/dashboard/export-files.zip").session(sessionA))
                .andExpect(status().isOk())
                .andReturn();
        byte[] zipBytes = result.getResponse().getContentAsByteArray();
        Map<String, byte[]> entries = readZipEntries(zipBytes);
        assertThat(entries.keySet()).containsExactlyInAnyOrder(
                "pedido-801/arte.png",
                "pedido-801/arte-2.png",
                "pedido-802/verso.png"
        );
        assertThat(entries.keySet()).noneMatch(name -> name.contains("..") || name.startsWith("/") || name.contains("segredo"));
        assertThat(entries.values()).allSatisfy(bytes -> assertThat(bytes.length).isGreaterThan(20));

        // Selected orderId ZIP only
        byte[] selectedZip = mvc.perform(get("/admin/dashboard/export-files.zip")
                        .param("orderId", "802")
                        .session(sessionA))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(readZipEntries(selectedZip).keySet()).containsExactly("pedido-802/verso.png");

        // Order with no files -> 404
        mvc.perform(get("/admin/dashboard/export-files.zip")
                        .param("orderId", "99999")
                        .session(sessionA))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value(portuguese
                        ? "Nenhum arquivo disponível para download nos pedidos selecionados."
                        : "No hay archivos disponibles para descargar en los pedidos seleccionados."));
    }


    @Test
    void oversizedZipReturns413WithLocalizedMessageWithoutConsumingDownloadQuota() throws Exception {
        var store = createStore(PlanType.PREMIUM_ULTRA, "BR");
        var session = sessionFor(store);
        long fileFieldId = fields.findWithRuleByStoreId(store.getStoreId()).stream()
                .filter(f -> f.getFieldType() == FieldType.FILE_UPLOAD).findFirst().orElseThrow().getId();
        String token = uploads.session(store.getStoreId());
        var f1 = uploads.upload(store.getStoreId(), PRODUCT_ID, fileFieldId, token, UUID.randomUUID().toString(),
                pngFile("grande.png", 0x123456));
        uploads.cart(store.getStoreId(), token, f1.id());
        var order = buildOrder(950L, "950", Instant.now(), "Cliente");
        ((ArrayNode) order.path("products").get(0).path("properties"))
                .addObject().put("name", "_ncf_file_" + fileFieldId).put("value", f1.reference());
        when(api.getOrder(any(), eq(950L))).thenReturn(order);
        uploadOrders.order(store.getStoreId(), 950L);
        // Simulate oversized recorded size > 250 MB in ledger
        jdbc.update("update buyer_uploads set size_bytes=? where id=?", 260_000_000L, f1.id());
        when(api.listOrdersForSales(any(), eq(1), eq(100), any(), any(), isNull(), isNull()))
                .thenReturn(json.createArrayNode().add(order));

        // Repeat 5 times (5 * 260 MB = 1.3 GB > 1 GB traffic cap): must always return 413, NEVER 429!
        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/admin/dashboard/export-files.zip").session(session))
                    .andExpect(status().isPayloadTooLarge())
                    .andExpect(jsonPath("$.error").value("O lote excede o limite de 200 arquivos ou 250 MB. Reduza o filtro ou selecione menos pedidos."));
        }
    }

    private static Map<String, byte[]> readZipEntries(byte[] zipBytes) throws Exception {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (var zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                result.put(entry.getName(), zis.readAllBytes());
            }
        }
        return result;
    }
}
