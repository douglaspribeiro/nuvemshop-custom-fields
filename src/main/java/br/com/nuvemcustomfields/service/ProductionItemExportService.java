package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Upload;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.service.OrderProductionService.Window;
import br.com.nuvemcustomfields.service.ProductionItemService.Filter;
import br.com.nuvemcustomfields.service.ProductionItemService.Item;
import br.com.nuvemcustomfields.service.ProductionItemService.Key;
import br.com.nuvemcustomfields.service.ProductionItemService.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProductionItemExportService {
    public enum Format {
        CSV("csv", new MediaType("text", "csv", StandardCharsets.UTF_8)),
        XLSX("xlsx", MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")),
        SHEETS("pdf", MediaType.APPLICATION_PDF),
        SHEETS_PREVIEW("pdf", MediaType.APPLICATION_PDF),
        LABELS("pdf", MediaType.APPLICATION_PDF),
        LABELS_PREVIEW("pdf", MediaType.APPLICATION_PDF);

        private final String extension;
        private final MediaType contentType;

        Format(String extension, MediaType contentType) {
            this.extension = extension;
            this.contentType = contentType;
        }

        public MediaType contentType() { return contentType; }
        public boolean inline() { return this == LABELS_PREVIEW || this == SHEETS_PREVIEW; }
        public String fileName() {
            String prefix = switch (this) {
                case SHEETS, SHEETS_PREVIEW -> "fichas";
                case LABELS, LABELS_PREVIEW -> "etiquetas-a4";
                default -> "itens";
            };
            return "producao-" + prefix + "." + extension;
        }
    }

    public record Selection(long storeId, Window window, Filter filter, List<Item> items) {}
    record Reference(String name, String url, boolean composition) {}
    record ExportItem(Item item, List<Reference> files, List<Reference> images) {}
    record Document(Window window, Filter filter, List<ExportItem> items) {}

    public static final int MAX_ITEMS = 100;
    private static final int CELL_CHUNK = 24_000;
    private static final int MAX_TEXT = 2_000_000;
    private static final List<String> COLUMNS = List.of(
            "pedido_id", "pedido_numero", "item_id", "data_pedido", "produto_id", "produto", "variante_id",
            "variacao", "quantidade", "status", "revisao", "prioridade", "data_prevista", "observacoes",
            "periodo_de", "periodo_ate", "filtros_json"
    );

    private final ProductionItemService items;
    private final ObjectMapper json;
    private final NuvemshopProperties properties;
    private final ProductionItemPrintService print;
    private final Semaphore renderSlots = new Semaphore(4);

    public ProductionItemExportService(ProductionItemService items, ObjectMapper json,
                                       NuvemshopProperties properties, ProductionItemPrintService print) {
        this.items = items;
        this.json = json;
        this.properties = properties;
        this.print = print;
    }

    public Selection select(Store store, Window window, Filter filter, Map<Key, Long> selected) {
        OrderProductionService.requireUltra(store);
        var available = items.list(store, window, filter);
        List<Item> result;
        if (selected == null) {
            result = available;
        } else {
            result = available.stream().filter(item -> selected.containsKey(item.key())).toList();
            if (result.size() != selected.size() || result.stream()
                    .anyMatch(item -> !Objects.equals(selected.get(item.key()), item.revision()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "production.export.selection.conflict");
            }
        }
        if (result.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.export.selection.empty");
        if (result.size() > MAX_ITEMS) throw limit();
        return new Selection(store.getStoreId(), window, filter, List.copyOf(result));
    }

    public byte[] write(Store store, Selection selection, Format format) throws IOException {
        OrderProductionService.requireUltra(store);
        if (selection.storeId() != store.getStoreId()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "production.access.denied");
        }
        if (!renderSlots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
        try {
            Document document = prepare(store, selection);
            var output = new ByteArrayOutputStream();
            switch (format) {
                case CSV -> output.write(csv(tabular(document)).getBytes(StandardCharsets.UTF_8));
                case XLSX -> xlsx(tabular(document), output);
                case SHEETS, SHEETS_PREVIEW -> print.sheets(document, output);
                case LABELS, LABELS_PREVIEW -> print.labels(document, output);
            }
            return output.toByteArray();
        } finally {
            renderSlots.release();
        }
    }

    private Document prepare(Store store, Selection selection) {
        var rows = new ArrayList<ExportItem>(selection.items().size());
        int totalText = 0;
        for (Item item : selection.items()) {
            totalText += encode(item).length();
            if (totalText > MAX_TEXT) throw limit();
            var base = itemUrl(item.key());
            var files = items.files(store, item).stream().map(upload -> file(item, upload, base)).toList();
            var images = new LinkedHashMap<String, Reference>();
            addImages(images, item.snapshot(), item.createdAt(), base);
            addImages(images, item.current(), item.createdAt(), base);
            rows.add(new ExportItem(item, files, List.copyOf(images.values())));
        }
        return new Document(selection.window(), selection.filter(), List.copyOf(rows));
    }

    private String itemUrl(Key key) {
        String origin = Objects.toString(properties.appBaseUrl(), "").strip().replaceAll("/+$", "");
        return origin + "/production/orders/" + key.orderId() + "/items/" + key.itemId();
    }

    private static Reference file(Item item, Upload upload, String base) {
        boolean composition = upload.id().equals(item.snapshot().composition())
                || (item.current() != null && upload.id().equals(item.current().composition()));
        return new Reference(upload.name(), base + "/files/" + upload.id(), composition);
    }

    private static void addImages(Map<String, Reference> images, Snapshot snapshot, Instant createdAt, String base) {
        if (snapshot == null) return;
        for (var choice : snapshot.images()) {
            String imageId = choice.imageId();
            String url = imageId == null || !Instant.now().isBefore(createdAt.plus(BuyerUploadPolicy.ORDER_RETENTION))
                    ? null : base + "/images/" + imageId;
            String label = choice.field() + " · " + choice.label();
            images.putIfAbsent(label + "\u0000" + imageId, new Reference(label, url, false));
        }
    }

    private record PartRow(List<String> fixed, List<String> answers, List<String> files) {}

    private List<List<String>> tabular(Document document) {
        var rows = new ArrayList<PartRow>();
        String filters = encode(document.filter());
        for (ExportItem row : document.items()) {
            var item = row.item();
            var snapshot = item.productionSnapshot();
            var fixed = List.of(Long.toString(item.key().orderId()), snapshot.orderNumber(),
                    Long.toString(item.key().itemId()), item.createdAt().toString(),
                    Long.toString(snapshot.productId()), snapshot.name(), Long.toString(snapshot.variantId()),
                    encode(snapshot.variant()), Integer.toString(snapshot.quantity()), item.work().state().name(),
                    item.review().name(), item.work().priority().name(), Objects.toString(item.work().dueDate(), ""),
                    item.work().notes(), document.window().from().toString(), document.window().to().toString(), filters);
            var answers = new LinkedHashMap<String, Object>();
            answers.put("original", item.snapshot().fields());
            if (item.current() != null && !item.current().equals(item.snapshot())) {
                answers.put("dados_originais", Map.of("produto_id", item.snapshot().productId(), "produto", item.snapshot().name(),
                        "variante_id", item.snapshot().variantId(), "variacao", item.snapshot().variant(),
                        "quantidade", item.snapshot().quantity()));
                answers.put("atual", Map.of("produto_id", item.current().productId(), "produto", item.current().name(),
                        "variante_id", item.current().variantId(), "variacao", item.current().variant(),
                        "quantidade", item.current().quantity(), "campos", item.current().fields()));
            }
            rows.add(new PartRow(fixed, chunks(encode(answers)),
                    chunks(encode(Map.of("anexos", row.files(), "imagens", row.images())))));
        }

        int answerColumns = rows.stream().mapToInt(row -> row.answers().size()).max().orElse(1);
        int fileColumns = rows.stream().mapToInt(row -> row.files().size()).max().orElse(1);
        var head = new ArrayList<>(COLUMNS);
        for (int n = 1; n <= answerColumns; n++) head.add("respostas_json_" + n);
        for (int n = 1; n <= fileColumns; n++) head.add("arquivos_json_" + n);
        var table = new ArrayList<List<String>>();
        table.add(head);
        for (PartRow row : rows) {
            var cells = new ArrayList<>(row.fixed());
            addColumns(cells, row.answers(), answerColumns);
            addColumns(cells, row.files(), fileColumns);
            table.add(cells);
        }
        return table;
    }

    private static void addColumns(List<String> row, List<String> parts, int columns) {
        row.addAll(parts);
        for (int i = parts.size(); i < columns; i++) row.add("");
    }

    private static List<String> chunks(String value) {
        List<String> parts = new ArrayList<>();
        for (int start = 0; start < value.length();) {
            int end = Math.min(start + CELL_CHUNK, value.length());
            if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
            parts.add((start == 0 ? "" : "~") + value.substring(start, end));
            start = end;
        }
        return parts;
    }

    private static String csv(List<List<String>> table) {
        StringBuilder result = new StringBuilder("\uFEFF");
        for (List<String> row : table) {
            result.append(row.stream().map(OrderProductionExportService::csvCell).collect(Collectors.joining(";")));
            result.append("\r\n");
        }
        return result.toString();
    }

    private static void xlsx(List<List<String>> table, ByteArrayOutputStream output) throws IOException {
        try (var workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("Itens");
            sheet.createFreezePane(3, 1);
            var style = workbook.createCellStyle();
            style.setWrapText(true);
            for (int i = 0; i < table.size(); i++) {
                Row row = sheet.createRow(i);
                List<String> cells = table.get(i);
                for (int col = 0; col < cells.size(); col++) {
                    var cell = row.createCell(col);
                    cell.setCellValue(cells.get(col));
                    if (i > 0) cell.setCellStyle(style);
                }
            }
            for (int col = 0; col < table.getFirst().size(); col++) sheet.setColumnWidth(col, (col >= COLUMNS.size() ? 40 : 20) * 256);
            workbook.write(output);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ResponseStatusException limit() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.export.selection.limit");
    }
}
