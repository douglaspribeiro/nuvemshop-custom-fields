package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Property;
import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Upload;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.service.OrderProductionService.Window;
import br.com.nuvemcustomfields.service.ProductionItemExportService.Format;
import br.com.nuvemcustomfields.service.ProductionItemService.Filter;
import br.com.nuvemcustomfields.service.ProductionItemService.Item;
import br.com.nuvemcustomfields.service.ProductionItemService.Key;
import br.com.nuvemcustomfields.service.ProductionItemService.Priority;
import br.com.nuvemcustomfields.service.ProductionItemService.Review;
import br.com.nuvemcustomfields.service.ProductionItemService.Snapshot;
import br.com.nuvemcustomfields.service.ProductionItemService.State;
import br.com.nuvemcustomfields.service.ProductionItemService.Work;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ProductionItemExportServiceTest {
    private final ProductionItemService items = mock(ProductionItemService.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final NuvemshopProperties properties = mock(NuvemshopProperties.class);
    private final ProductionItemExportService service = new ProductionItemExportService(items, json, properties,
            new ProductionItemPrintService(messages()));
    private final Store store = store(10L, PlanType.PREMIUM_ULTRA);
    private final LocalDate today = LocalDate.now(OrderProductionService.PRODUCTION_ZONE);
    private final Window window = Window.resolve(null, null, today);
    private final Filter filter = new Filter("12", "Caneca", "Ébano", State.READY);

    @BeforeEach
    void setup() {
        when(properties.appBaseUrl()).thenReturn("https://app.example.test/");
    }

    @Test
    void validatesExactSelectionRevisionStoreAndFilter() {
        var item = item(8_500_000_022L, "Ángela", 1);
        when(items.list(store, window, filter)).thenReturn(List.of(item));
        when(items.list(store, window, new Filter("15", "", "", null))).thenReturn(List.of());

        var selected = service.select(store, window, filter, Map.of(item.key(), item.revision()));
        assertThat(selected.items()).containsExactly(item);
        assertThat(service.select(store, window, filter, null).items()).containsExactly(item);
        assertThatThrownBy(() -> service.select(store, window, filter, Map.of(item.key(), item.revision() - 1)))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.select(store, window, new Filter("15", "", "", null), Map.of(item.key(), item.revision())))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.select(store, window, filter, Map.of(new Key(12, 999), 1L)))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.select(store(11L, PlanType.FREE), window, filter, null))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.write(store(11L, PlanType.PREMIUM_ULTRA), selected, Format.CSV))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void csvAndXlsxHaveOneLinePerExactItemWithSafeValuesAndAuthorizedReferences() throws Exception {
        var first = item(8_500_000_022L, "Ángela\nsegunda linha; \"aspas\"", 2);
        var second = item(8_500_000_023L, "Bía", 1);
        when(items.list(store, window, filter)).thenReturn(List.of(first, second));
        when(items.files(store, first)).thenReturn(List.of(new Upload("art", "Arte Final.png")));
        var selection = service.select(store, window, filter, null);

        String csv = new String(service.write(store, selection, Format.CSV), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF").contains("'=1+1", "Ángela\\nsegunda linha", "Bía")
                .contains("/production/orders/12/items/8500000022/files/art").doesNotContain("/admin/buyer-uploads");
        assertThat(csv.split("\r\n")).hasSize(3);

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.write(store, selection, Format.XLSX)))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getPhysicalNumberOfRows()).isEqualTo(3);
            var row = sheet.getRow(1);
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("8500000022");
            assertThat(sheet.getRow(2).getCell(2).getStringCellValue()).isEqualTo("8500000023");
            assertThat(row.getCell(13).getCellType()).isEqualTo(CellType.STRING);
            assertThat(row.getCell(13).getStringCellValue()).isEqualTo("=1+1");
            var original = json.readTree(row.getCell(17).getStringCellValue()).path("original").get(0).path("value").asText();
            assertThat(original).isEqualTo("Ángela\nsegunda linha; \"aspas\"");
            assertThat(row.getCell(18).getStringCellValue()).contains("Arte Final.png", "\"composition\":true");
        }
    }

    @Test
    void xlsxKeepsLongAnswersUsingContinuationColumnsWithoutLosingSurrogatePairs() throws Exception {
        String answer = "é🎨".repeat(12_000);
        var item = item(8_500_000_022L, answer, 1);
        when(items.list(store, window, filter)).thenReturn(List.of(item));
        var selection = service.select(store, window, filter, null);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.write(store, selection, Format.XLSX)))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getPhysicalNumberOfRows()).isEqualTo(2);
            assertThat(sheet.getRow(0).getCell(18).getStringCellValue()).isEqualTo("respostas_json_2");
            var row = sheet.getRow(1);
            String complete = row.getCell(17).getStringCellValue() + row.getCell(18).getStringCellValue().substring(1);
            assertThat(json.readTree(complete).path("original").get(0).path("value").asText()).isEqualTo(answer);
        }
    }

    @Test
    void sheetsAndA4LabelsPaginateCompleteInstructionsAndKeepLinksOnTheCorrectItem() throws Exception {
        String answer = "Ação da manhã\n".repeat(75) + "Último trecho para impressão";
        var item = item(8_500_000_022L, answer, 2);
        when(items.list(store, window, filter)).thenReturn(List.of(item));
        when(items.files(store, item)).thenReturn(List.of(new Upload("art", "Arte Final.png")));
        var selection = service.select(store, window, filter, null);
        LocaleContextHolder.setLocale(Locale.forLanguageTag("pt-BR"));
        try (var sheets = Loader.loadPDF(service.write(store, selection, Format.SHEETS));
             var labels = Loader.loadPDF(service.write(store, selection, Format.LABELS));
             var preview = Loader.loadPDF(service.write(store, selection, Format.LABELS_PREVIEW))) {
            var stripper = new PDFTextStripper();
            assertThat(sheets.getNumberOfPages()).isGreaterThan(1);
            assertThat(stripper.getText(sheets)).contains("Ação da manhã", "Último trecho para impressão", "8500000022", "Filtros:");
            assertThat(sheets.getPages()).anySatisfy(page -> assertThat(page.getAnnotations()).anySatisfy(annotation -> {
                var link = (PDAnnotationLink) annotation;
                assertThat(((PDActionURI) link.getAction()).getURI()).endsWith("/items/8500000022/files/art");
            }));
            assertThat(labels.getNumberOfPages()).isGreaterThan(1).isEqualTo(preview.getNumberOfPages());
            assertThat(labels.getPage(0).getMediaBox().getWidth()).isEqualTo(PDRectangle.A4.getWidth());
            assertThat(labels.getPage(0).getMediaBox().getHeight()).isEqualTo(PDRectangle.A4.getHeight());
            assertThat(stripper.getText(labels)).contains("Unidade 1/2", "Unidade 2/2", "Último trecho para impressão");
            assertThat(stripper.getText(preview)).isEqualTo(stripper.getText(labels));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void filtersAndExportsUseReviewedVariantAndQuantityWhilePendingLinesKeepTheirOriginalDetails() throws Exception {
        var original = item(8_500_000_022L, "Ana", 1);
        var edited = new Snapshot("12", 5, 42, "Caneca", List.of("Verde"), 3, null,
                original.snapshot().fields(), List.of(), List.of(), null);
        var newVariant = new Filter("12", "Caneca", "Verde", State.READY);
        var changed = new Item(original.key(), original.createdAt(), original.snapshot(), edited,
                Review.CHANGED, original.work(), original.revision() + 1);
        assertThat(newVariant.matches(changed)).isFalse();
        assertThat(filter.matches(changed)).isTrue();
        when(items.list(store, window, filter)).thenReturn(List.of(changed));
        var pending = service.select(store, window, filter, null);
        assertThatThrownBy(() -> service.write(store, pending, Format.LABELS_PREVIEW))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(service.write(store, pending, Format.SHEETS)).isNotEmpty();

        var reviewed = new Item(original.key(), original.createdAt(), original.snapshot(), edited,
                Review.NONE, original.work(), original.revision() + 2);
        assertThat(filter.matches(reviewed)).isFalse();
        assertThat(newVariant.matches(reviewed)).isTrue();
        assertThat(new Filter("", "", "42", null).matches(reviewed)).isTrue();
        when(items.list(store, window, newVariant)).thenReturn(List.of(reviewed));
        var selection = service.select(store, window, newVariant, Map.of(reviewed.key(), reviewed.revision()));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(service.write(store, selection, Format.XLSX)))) {
            var row = workbook.getSheetAt(0).getRow(1);
            assertThat(row.getCell(6).getStringCellValue()).isEqualTo("42");
            assertThat(row.getCell(7).getStringCellValue()).isEqualTo("[\"Verde\"]");
            assertThat(row.getCell(8).getStringCellValue()).isEqualTo("3");
        }
        LocaleContextHolder.setLocale(Locale.forLanguageTag("pt-BR"));
        try (var labels = Loader.loadPDF(service.write(store, selection, Format.LABELS))) {
            assertThat(new PDFTextStripper().getText(labels)).contains("Verde", "Unidade 3/3").doesNotContain("Unidade 1/1");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void refusesAnOversizedLabelRunBeforeReturningAnyDocument() {
        var item = item(8_500_000_022L, "Ana", 401);
        when(items.list(store, window, filter)).thenReturn(List.of(item));
        var selection = service.select(store, window, filter, null);
        assertThatThrownBy(() -> service.write(store, selection, Format.LABELS))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
    }

    private static Store store(long id, PlanType plan) {
        var store = new Store();
        store.setStoreId(id);
        store.setPlan(plan);
        return store;
    }

    private static Item item(long id, String answer, int quantity) {
        var snapshot = new Snapshot("12", 5, 20, "Caneca", List.of("Ébano"), quantity, null,
                List.of(new Property("Estampa", answer, List.of())), List.of("art"), List.of(), "art");
        return new Item(new Key(12, id), Instant.now().minusSeconds(3600), snapshot, snapshot,
                Review.NONE, new Work(State.READY, Priority.HIGH, LocalDate.of(2026, 12, 10), "=1+1"), 7);
    }

    private static Messages messages() {
        var source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        return new Messages(source);
    }
}
