package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.service.ProductionItemExportService.Document;
import br.com.nuvemcustomfields.service.ProductionItemExportService.ExportItem;
import br.com.nuvemcustomfields.service.ProductionItemExportService.Reference;
import br.com.nuvemcustomfields.service.ProductionItemService.Item;
import br.com.nuvemcustomfields.service.ProductionItemService.Snapshot;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ProductionItemPrintService {
    static final int MAX_LABELS = 400;
    private static final int MAX_SHEET_PAGES = 100;
    private static final int LABEL_COLUMNS = 2;
    private static final int LABEL_ROWS = 4;
    private static final int LABELS_PER_PAGE = LABEL_COLUMNS * LABEL_ROWS;
    private static final float MARGIN = 28;
    private static final float WIDTH = PDRectangle.A4.getWidth();
    private static final float HEIGHT = PDRectangle.A4.getHeight();
    private static final float LABEL_WIDTH = (WIDTH - 2 * MARGIN) / LABEL_COLUMNS;
    private static final float LABEL_HEIGHT = (HEIGHT - 2 * MARGIN - 32) / LABEL_ROWS;
    private static final float LABEL_FONT = 9;
    private static final float LABEL_LINE = 12;
    private static final float SHEET_FONT = 11;
    private static final float SHEET_LINE = 15;
    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private final Messages messages;

    ProductionItemPrintService(Messages messages) {
        this.messages = messages;
    }

    private record Text(String value, String url) {
        Text(String value) { this(value, null); }
    }
    private record Card(String identity, String subtitle, List<Text> rows) {}

    void sheets(Document source, OutputStream output) throws IOException {
        try (var document = new PDDocument()) {
            var text = new TextLayout(font(document));
            String period = period(source);
            String filters = filterSummary(source);
            document.getDocumentInformation().setSubject(period + " · " + filters);
            List<ExportItem> rows = source.items().stream().sorted(
                    Comparator.comparingLong((ExportItem row) -> row.item().key().orderId())
                            .thenComparingLong(row -> row.item().key().itemId())).toList();
            for (ExportItem row : rows) {
                var textRows = body(row);
                textRows.add(new Text(filters));
                var body = text.wrap(textRows, WIDTH - 2 * MARGIN, SHEET_FONT);
                int capacity = (int) ((HEIGHT - 2 * MARGIN - 95) / SHEET_LINE);
                int pages = portions(body.size(), capacity);
                if (document.getNumberOfPages() + pages > MAX_SHEET_PAGES) throw limit();
                for (int part = 0; part < pages; part++) {
                    var page = new PDPage(PDRectangle.A4);
                    document.addPage(page);
                    try (var canvas = new PDPageContentStream(document, page)) {
                        text.draw(page, canvas, new Text(messages.get("production.item.sheet")), MARGIN, HEIGHT - 38, 16);
                        text.draw(page, canvas, new Text(identity(row.item())), MARGIN, HEIGHT - 61, 12);
                        text.draw(page, canvas, new Text(period), MARGIN, HEIGHT - 78, 9);
                        text.draw(page, canvas, new Text(part(part, pages)), MARGIN, HEIGHT - 94, 9);
                        drawRows(page, canvas, text, portion(body, part, capacity), MARGIN, HEIGHT - 120, SHEET_FONT, SHEET_LINE);
                    }
                }
            }
            document.save(output);
        }
    }

    void labels(Document source, OutputStream output) throws IOException {
        if (source.items().stream().anyMatch(row -> row.item().review() != ProductionItemService.Review.NONE)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "production.export.print.review");
        }
        try (var document = new PDDocument()) {
            var text = new TextLayout(font(document));
            document.getDocumentInformation().setSubject(period(source) + " · " + filterSummary(source));
            List<Card> cards = new ArrayList<>();
            int capacity = (int) ((LABEL_HEIGHT - 43) / LABEL_LINE);
            for (ExportItem row : source.items()) {
                int quantity = row.item().productionSnapshot().quantity();
                var body = text.wrap(body(row), LABEL_WIDTH - 18, LABEL_FONT);
                int parts = portions(body.size(), capacity);
                if (quantity <= 0 || (long) quantity * parts + cards.size() > MAX_LABELS) throw limit();
                for (int unit = 1; unit <= quantity; unit++) {
                    for (int part = 0; part < parts; part++) {
                        String subtitle = messages.get("production.export.unit", unit, quantity) + "  ·  " + part(part, parts);
                        cards.add(new Card(identity(row.item()), subtitle, portion(body, part, capacity)));
                    }
                }
            }
            int pages = portions(cards.size(), LABELS_PER_PAGE);
            for (int i = 0; i < pages; i++) {
                var page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (var canvas = new PDPageContentStream(document, page)) {
                    text.draw(page, canvas, new Text(period(source) + "  ·  " + part(i, pages)), MARGIN, HEIGHT - 32, 10);
                    List<Card> pageCards = portion(cards, i, LABELS_PER_PAGE);
                    for (int index = 0; index < pageCards.size(); index++) {
                        drawCard(page, canvas, text, pageCards.get(index), index);
                    }
                }
            }
            document.save(output);
        }
    }

    private void drawCard(PDPage page, PDPageContentStream canvas, TextLayout text, Card card, int index) throws IOException {
        float x = MARGIN + index % LABEL_COLUMNS * LABEL_WIDTH;
        float top = HEIGHT - MARGIN - 22 - index / LABEL_COLUMNS * LABEL_HEIGHT;
        canvas.setLineWidth(0.4f);
        canvas.addRect(x, top - LABEL_HEIGHT, LABEL_WIDTH, LABEL_HEIGHT);
        canvas.stroke();
        text.draw(page, canvas, new Text(card.identity()), x + 9, top - 15, 9);
        text.draw(page, canvas, new Text(card.subtitle()), x + 9, top - 29, 9);
        drawRows(page, canvas, text, card.rows(), x + 9, top - 44, LABEL_FONT, LABEL_LINE);
    }

    private static void drawRows(PDPage page, PDPageContentStream canvas, TextLayout text, List<Text> rows,
                                 float x, float y, float size, float step) throws IOException {
        for (Text line : rows) {
            text.draw(page, canvas, line, x, y, size);
            y -= step;
        }
    }

    private List<Text> body(ExportItem row) {
        Item item = row.item();
        var output = new ArrayList<Text>();
        output.add(new Text(messages.get("production.export.orderNumber", item.snapshot().orderNumber())));
        output.add(new Text(messages.get("production.item.original")));
        describe(output, item.snapshot());
        if (item.current() != null && !item.current().equals(item.snapshot())) {
            output.add(new Text(messages.get("production.item.current")));
            describe(output, item.current());
        }
        output.add(new Text(messages.get("production.filter.status") + " · "
                + messages.get("production.item.state." + item.work().state().name())));
        if (item.review() != ProductionItemService.Review.NONE) {
            output.add(new Text(messages.get("production.item.review." + item.review().name())));
        }
        output.add(new Text(messages.get("production.item.priority") + " · "
                + messages.get("production.item.priority." + item.work().priority().name())));
        if (item.work().dueDate() != null) output.add(new Text(messages.get("production.item.dueOn", item.work().dueDate())));
        if (!item.work().notes().isBlank()) output.add(new Text(messages.get("production.item.notes") + " · " + item.work().notes()));
        references(output, "production.item.images", row.images());
        references(output, "production.item.attachments", row.files());
        return output;
    }

    private void describe(List<Text> output, Snapshot snapshot) {
        output.add(new Text(snapshot.name()));
        output.add(new Text(messages.get("production.item.productRef", Long.toString(snapshot.productId()),
                Long.toString(snapshot.variantId()), Integer.toString(snapshot.quantity()))));
        if (!snapshot.variant().isEmpty()) output.add(new Text(String.join(" · ", snapshot.variant())));
        for (var field : snapshot.fields()) output.add(new Text(field.label() + " · " + field.value()));
    }

    private void references(List<Text> output, String heading, List<Reference> refs) {
        if (refs.isEmpty()) return;
        output.add(new Text(messages.get(heading)));
        refs.forEach(ref -> {
            String name = ref.composition() ? messages.get("production.item.composition") + " · " + ref.name() : ref.name();
            output.add(new Text(ref.url() == null ? name + " · " + messages.get("production.export.referenceUnavailable") : name, ref.url()));
        });
    }

    private String identity(Item item) {
        return messages.get("production.export.identity", Long.toString(item.key().orderId()), Long.toString(item.key().itemId()));
    }

    private String period(Document source) {
        return messages.get("production.export.period", source.window().from(), source.window().to());
    }

    private String filterSummary(Document source) {
        var filter = source.filter();
        List<String> applied = new ArrayList<>();
        if (!filter.order().isBlank()) applied.add(messages.get("production.item.order") + " · " + filter.order());
        if (!filter.product().isBlank()) applied.add(messages.get("production.item.product") + " · " + filter.product());
        if (!filter.variant().isBlank()) applied.add(messages.get("production.item.variant") + " · " + filter.variant());
        if (filter.state() != null) applied.add(messages.get("production.item.state." + filter.state().name()));
        String values = applied.isEmpty() ? "—" : String.join(" | ", applied);
        return messages.get("production.export.filterSummary", values);
    }

    private String part(int part, int total) { return messages.get("production.export.part", part + 1, total); }

    private static int portions(int count, int size) { return Math.ceilDiv(count, size); }

    private static <T> List<T> portion(List<T> list, int index, int size) {
        return list.subList(index * size, Math.min((index + 1) * size, list.size()));
    }

    private static PDType0Font font(PDDocument document) throws IOException {
        try (var resource = PDDocument.class.getResourceAsStream(FONT)) {
            if (resource == null) throw new IOException("PDF font unavailable");
            return PDType0Font.load(document, resource);
        }
    }

    private static ResponseStatusException limit() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.export.print.limit");
    }

    private static final class TextLayout {
        private final PDType0Font font;
        private final Map<Integer, String> glyphs = new HashMap<>();
        private final Map<String, Float> widths = new HashMap<>();

        TextLayout(PDType0Font font) { this.font = font; }

        private String glyph(int codePoint) throws IOException {
            String previous = glyphs.get(codePoint);
            if (previous != null) return previous;
            String value = new String(Character.toChars(codePoint));
            if (codePoint == '\t') {
                value = "    ";
            } else {
                try {
                    font.encode(value);
                } catch (IllegalArgumentException ex) {
                    value = "\\u{%X}".formatted(codePoint);
                }
            }
            glyphs.put(codePoint, value);
            return value;
        }

        private float width(String value) throws IOException {
            Float previous = widths.get(value);
            if (previous != null) return previous;
            float width = font.getStringWidth(value) / 1000f;
            if (value.length() <= 12 && widths.size() < 4096) widths.put(value, width);
            return width;
        }

        private String safe(String value) throws IOException {
            StringBuilder result = new StringBuilder();
            for (int offset = 0; offset < value.length();) {
                int cp = value.codePointAt(offset);
                result.append(glyph(cp));
                offset += Character.charCount(cp);
            }
            return result.toString();
        }

        List<Text> wrap(List<Text> text, float maxWidth, float size) throws IOException {
            var lines = new ArrayList<Text>();
            for (Text row : text) {
                for (String paragraph : row.value().split("\\R", -1)) {
                    String pending = "";
                    String[] words = safe(paragraph).split(" ", -1);
                    for (int i = 0; i < words.length; i++) {
                        String word = words[i] + (i < words.length - 1 ? " " : "");
                        if (width(pending + word) * size <= maxWidth) {
                            pending += word;
                            continue;
                        }
                        if (!pending.isEmpty()) lines.add(new Text(pending, row.url()));
                        pending = "";
                        for (int offset = 0; offset < word.length();) {
                            int cp = word.codePointAt(offset);
                            String letter = new String(Character.toChars(cp));
                            if (!pending.isEmpty() && width(pending + letter) * size > maxWidth) {
                                lines.add(new Text(pending, row.url()));
                                pending = "";
                            }
                            pending += letter;
                            offset += Character.charCount(cp);
                        }
                    }
                    lines.add(new Text(pending, row.url()));
                }
                if (lines.size() > 10_000) throw limit();
            }
            return lines;
        }

        void draw(PDPage page, PDPageContentStream canvas, Text line, float x, float y, float size) throws IOException {
            String value = safe(Objects.toString(line.value(), ""));
            if (value.isEmpty()) return;
            canvas.beginText();
            canvas.setFont(font, size);
            canvas.newLineAtOffset(x, y);
            canvas.showText(value);
            canvas.endText();
            if (line.url() != null) {
                var link = new PDAnnotationLink();
                link.setRectangle(new PDRectangle(x, y - 2, width(value) * size, size + 3));
                var style = new PDBorderStyleDictionary();
                style.setWidth(0);
                link.setBorderStyle(style);
                var action = new PDActionURI();
                action.setURI(line.url());
                link.setAction(action);
                page.getAnnotations().add(link);
            }
        }
    }
}
