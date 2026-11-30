package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.OrderProductionStatus.State;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.service.BuyerUploadService.ArchiveFile;
import br.com.nuvemcustomfields.service.OrderProductionService.Order;
import br.com.nuvemcustomfields.service.OrderProductionService.Window;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderProductionExportService {

    public static final int MAX_ZIP_FILES = 200;
    public static final long MAX_ZIP_BYTES = 250_000_000L;

    private static final int EXCEL_MAX_CELL_LENGTH = 32_767;
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final Messages messages;
    private final BuyerUploadService buyerUploads;
    private final NuvemshopProperties nuvemshopProperties;

    public OrderProductionExportService(Messages messages, BuyerUploadService buyerUploads,
                                        NuvemshopProperties nuvemshopProperties) {
        this.messages = messages;
        this.buyerUploads = buyerUploads;
        this.nuvemshopProperties = nuvemshopProperties;
    }

    public record PreparedZipEntry(String entryPath, ArchiveFile file) {}
    public record PreparedZip(long storeId, List<PreparedZipEntry> entries, long totalBytes) {}

    public void writeCsv(List<Order> orders, Writer out) throws IOException {
        out.write('\uFEFF');
        List<String> headers = List.of(
                messages.get("admin.dashboard.export.order"),
                messages.get("admin.dashboard.export.date"),
                messages.get("production.export.status"),
                messages.get("admin.dashboard.export.item"),
                messages.get("admin.dashboard.export.productId"),
                messages.get("admin.dashboard.export.product"),
                messages.get("admin.dashboard.export.quantity"),
                messages.get("admin.dashboard.export.field"),
                messages.get("admin.dashboard.export.answer")
        );
        out.write(headers.stream().map(OrderProductionExportService::csvCell).collect(Collectors.joining(";")) + "\r\n");
        for (var order : orders) {
            String statusLabel = messages.get(order.status().messageKey());
            var summary = order.details();
            for (var item : summary.items()) {
                for (var field : item.fieldGroups()) {
                    String answer = field.files().isEmpty()
                            ? field.value()
                            : field.files().stream().map(PersonalizedOrderSummary.Upload::name).collect(Collectors.joining("; "));
                    List<String> cells = List.of(
                            String.valueOf(summary.number()),
                            summary.createdAt(),
                            statusLabel,
                            String.valueOf(item.position()),
                            item.productId(),
                            item.name(),
                            String.valueOf(item.quantity()),
                            field.label(),
                            answer
                    );
                    out.write(cells.stream().map(OrderProductionExportService::csvCell).collect(Collectors.joining(";")) + "\r\n");
                }
            }
        }
        out.flush();
    }

    public void writeXlsx(List<Order> orders, OutputStream out) throws IOException {
        writeXlsx(null, orders, out);
    }

    public void writeXlsx(Store store, List<Order> orders, OutputStream out) throws IOException {
        ZoneId zone = zoneFor(store);
        SXSSFWorkbook workbook = new SXSSFWorkbook(100);
        workbook.setCompressTempFiles(true);
        try {
            String sheetName = sanitizeSheetName(messages.get("production.export.sheet"));
            Sheet sheet = workbook.createSheet(sheetName);
            sheet.createFreezePane(0, 1);

            CellStyle headerStyle = workbook.createCellStyle();
            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            List<String> headers = List.of(
                    messages.get("admin.dashboard.export.order"),
                    messages.get("admin.dashboard.export.date"),
                    messages.get("production.export.status"),
                    messages.get("admin.dashboard.export.item"),
                    messages.get("admin.dashboard.export.productId"),
                    messages.get("admin.dashboard.export.product"),
                    messages.get("admin.dashboard.export.quantity"),
                    messages.get("admin.dashboard.export.field"),
                    messages.get("admin.dashboard.export.answer"),
                    messages.get("production.export.files")
            );
            int[] widths = {14, 22, 18, 8, 16, 32, 12, 24, 38, 46};
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < headers.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers.get(i));
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, widths[i] * 256);
            }

            int rowIndex = 1;
            for (var order : orders) {
                String statusLabel = messages.get(order.status().messageKey());
                var summary = order.details();
                for (var item : summary.items()) {
                    for (var field : item.fieldGroups()) {
                        Row row = sheet.createRow(rowIndex++);
                        String answer = field.files().isEmpty()
                                ? field.value()
                                : field.files().stream().map(PersonalizedOrderSummary.Upload::name).collect(Collectors.joining("; "));
                        String filesColumn = field.files().isEmpty()
                                ? ""
                                : field.files().stream()
                                        .map(file -> file.name() + " (" + downloadLink(file.id()) + ")")
                                        .collect(Collectors.joining("; "));
                        setTextCell(row, 0, String.valueOf(summary.number()));
                        setTextCell(row, 1, formatDisplayDate(summary.createdAt(), zone));
                        setTextCell(row, 2, statusLabel);
                        row.createCell(3).setCellValue(item.position());
                        setTextCell(row, 4, item.productId());
                        setTextCell(row, 5, item.name());
                        row.createCell(6).setCellValue(item.quantity());
                        setTextCell(row, 7, field.label());
                        setTextCell(row, 8, answer);
                        setTextCell(row, 9, filesColumn);
                    }
                }
            }
            workbook.write(out);
            out.flush();
        } finally {
            workbook.dispose();
            workbook.close();
        }
    }

    public void writePdf(Store store, Window window, State filter, List<Order> orders, OutputStream out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            PdfWriter writer = new PdfWriter(document, regular, bold);

            String storeName = store.getStoreName() == null || store.getStoreName().isBlank()
                    ? messages.get("merchant.store.fallback")
                    : store.getStoreName().strip();
            String statusText = filter == null
                    ? messages.get("production.filter.status.all")
                    : messages.get(filter.messageKey());
            String periodText = window.from().format(DATE_FORMAT) + " - " + window.to().format(DATE_FORMAT);
            ZoneId zone = zoneFor(store);
            String generatedAt = ZonedDateTime.now(zone).format(DATE_TIME_FORMAT);

            writer.writeHeading(messages.get("production.pdf.title") + " - " + storeName, 15f);
            writer.writeText(messages.get("production.pdf.meta", periodText, statusText, orders.size(), generatedAt), 9.5f, 0f, false);
            writer.gap(8f);
            writer.drawRule();
            writer.gap(10f);

            if (orders.isEmpty()) {
                writer.writeText(messages.get("production.orders.empty"), 11f, 0f, false);
            } else {
                for (var order : orders) {
                    var summary = order.details();
                    String orderHeader = messages.get("merchant.orders.order", summary.number())
                            + "  |  " + formatDisplayDate(summary.createdAt(), zone)
                            + "  |  " + messages.get("production.export.status") + ": " + messages.get(order.status().messageKey());
                    writer.ensureSpace(46f);
                    writer.writeOrderBanner(orderHeader);
                    writer.gap(6f);

                    for (var item : summary.items()) {
                        writer.ensureSpace(32f);
                        StringBuilder itemTitle = new StringBuilder();
                        itemTitle.append(messages.get("merchant.orders.item", item.position()));
                        if (item.name() != null && !item.name().isBlank()) {
                            itemTitle.append(" - ").append(item.name());
                        }
                        itemTitle.append(" (").append(messages.get("merchant.orders.productId", item.productId())).append(")");
                        if (item.quantity() > 0) {
                            itemTitle.append("  |  ").append(messages.get("merchant.orders.quantity", item.quantity()));
                        }
                        writer.writeText(itemTitle.toString(), 10.5f, 6f, true);
                        writer.gap(2f);

                        for (var field : item.fieldGroups()) {
                            if (field.files().isEmpty()) {
                                String line = field.label() + ": " + (field.value() == null ? "" : field.value());
                                writer.writeText(line, 9.5f, 16f, false);
                            } else {
                                String fileNames = field.files().stream()
                                        .map(PersonalizedOrderSummary.Upload::name)
                                        .collect(Collectors.joining(", "));
                                String line = messages.get("production.pdf.attachments", field.label(), field.files().size(), fileNames);
                                writer.writeText(line, 9.5f, 16f, false);
                            }
                        }
                        writer.gap(5f);
                    }
                    writer.gap(6f);
                }
            }
            writer.closeCurrent();
            writePageFooters(document, regular);
            document.save(out);
            out.flush();
        }
    }

    public PreparedZip prepareZip(Store store, List<Order> orders, Collection<Long> selectedOrderIds) {
        OrderProductionService.requireUltra(store);
        Set<Long> selectedIds = selectedOrderIds == null
                ? Set.of()
                : selectedOrderIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());

        record FileOwner(long orderId, String orderNumber) {}
        Map<String, FileOwner> owners = new LinkedHashMap<>();
        for (var order : orders) {
            var summary = order.details();
            if (!selectedIds.isEmpty() && !selectedIds.contains(summary.id())) {
                continue;
            }
            for (var item : summary.items()) {
                for (var field : item.fieldGroups()) {
                    for (var file : field.files()) {
                        owners.putIfAbsent(file.id(), new FileOwner(summary.id(), summary.number()));
                        if (owners.size() > MAX_ZIP_FILES) {
                            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.zip.limit");
                        }
                    }
                }
            }
        }
        if (owners.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "production.zip.empty");
        }

        List<String> fileIds = List.copyOf(owners.keySet());
        BuyerUploadService.Archive archive;
        try {
            archive = buyerUploads.archive(store.getStoreId(), fileIds, MAX_ZIP_BYTES);
        } catch (BuyerUploadLedger.Rejected ex) {
            if ("upload.archive.limit".equals(ex.getMessage())) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.zip.limit");
            }
            throw ex;
        }
        if (archive.bytes() > MAX_ZIP_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.zip.limit");
        }

        Map<String, ArchiveFile> byId = new HashMap<>();
        for (var file : archive.files()) {
            byId.put(file.id(), file);
        }

        Set<String> usedPaths = new HashSet<>();
        List<PreparedZipEntry> entries = new ArrayList<>();
        for (var entry : owners.entrySet()) {
            ArchiveFile file = byId.get(entry.getKey());
            if (file == null || file.orderId() != entry.getValue().orderId()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "production.zip.empty");
            }
            String folder = "pedido-" + safeOrderNumber(entry.getValue().orderNumber(), entry.getValue().orderId());
            String fileName = safeFileName(file.name());
            String entryPath = uniqueEntryPath(folder, fileName, usedPaths);
            entries.add(new PreparedZipEntry(entryPath, file));
        }
        return new PreparedZip(store.getStoreId(), List.copyOf(entries), archive.bytes());
    }

    public void streamZip(PreparedZip zip, OutputStream out) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.setLevel(Deflater.BEST_SPEED);
            for (var item : zip.entries()) {
                ZipEntry entry = new ZipEntry(item.entryPath());
                zos.putNextEntry(entry);
                try (var input = buyerUploads.openArchiveFile(item.file())) {
                    input.transferTo(zos);
                }
                zos.closeEntry();
            }
            zos.finish();
        }
    }

    static String safeOrderNumber(String rawNumber, long orderId) {
        String cleaned = rawNumber == null ? "" : rawNumber.strip().replaceAll("[^A-Za-z0-9_-]", "");
        return cleaned.isEmpty() ? Long.toString(orderId) : cleaned.substring(0, Math.min(cleaned.length(), 40));
    }

    static String safeFileName(String rawName) {
        String name = rawName == null ? "" : rawName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").strip();
        while (name.contains("..")) {
            name = name.replace("..", ".");
        }
        name = name.replaceAll("[^A-Za-z0-9._ -]", "_");
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        name = name.strip();
        if (name.isEmpty()) {
            return "arquivo";
        }
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && name.length() - dot <= 12) {
                String ext = name.substring(dot);
                name = name.substring(0, 120 - ext.length()) + ext;
            } else {
                name = name.substring(0, 120);
            }
        }
        return name;
    }

    private static String uniqueEntryPath(String folder, String fileName, Set<String> usedLowercase) {
        String candidate = folder + "/" + fileName;
        if (usedLowercase.add(candidate.toLowerCase(Locale.ROOT))) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 2; i < 10_000; i++) {
            String next = folder + "/" + stem + "-" + i + ext;
            if (usedLowercase.add(next.toLowerCase(Locale.ROOT))) {
                return next;
            }
        }
        throw new IllegalStateException("Too many duplicate file names in ZIP archive.");
    }

    public static String csvCell(String value) {
        String text = sanitizeSpreadsheetText(value);
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    public static String sanitizeSpreadsheetText(String value) {
        String text = value == null ? "" : value;
        String trimmed = text.stripLeading();
        if ((!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0)
                || text.startsWith("\t") || text.startsWith("\r") || text.startsWith("\n")) {
            text = "'" + text;
        }
        return text;
    }

    private static void setTextCell(Row row, int column, String value) {
        String safe = sanitizeSpreadsheetText(value);
        if (safe.length() > EXCEL_MAX_CELL_LENGTH) {
            safe = safe.substring(0, EXCEL_MAX_CELL_LENGTH);
        }
        row.createCell(column).setCellValue(safe);
    }

    private String downloadLink(String uploadId) {
        String base = nuvemshopProperties == null || nuvemshopProperties.appBaseUrl() == null
                ? ""
                : nuvemshopProperties.appBaseUrl().strip().replaceAll("/+$", "");
        return base + "/admin/buyer-uploads/" + uploadId + "/download";
    }

    private static String sanitizeSheetName(String raw) {
        String name = raw == null || raw.isBlank() ? "Producao" : raw.replaceAll("[\\\\/?*\\[\\]:]", " ").strip();
        return name.length() > 31 ? name.substring(0, 31) : name;
    }

    public static ZoneId zoneFor(Store store) {
        String country = store == null || store.getStoreCountryCode() == null
                ? "BR" : store.getStoreCountryCode().strip().toUpperCase(Locale.ROOT);
        return switch (country) {
            case "MX" -> ZoneId.of("America/Mexico_City");
            case "CO" -> ZoneId.of("America/Bogota");
            case "CL" -> ZoneId.of("America/Santiago");
            case "AR" -> ZoneId.of("America/Argentina/Buenos_Aires");
            case "UY" -> ZoneId.of("America/Montevideo");
            default -> OrderProductionService.PRODUCTION_ZONE;
        };
    }

    static String formatDisplayDate(String raw, ZoneId zone) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            Instant instant = OffsetDateTime.parse(raw.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2")).toInstant();
            return instant.atZone(zone == null ? OrderProductionService.PRODUCTION_ZONE : zone).format(DATE_TIME_FORMAT);
        } catch (DateTimeParseException ex) {
            return raw;
        }
    }

    private void writePageFooters(PDDocument document, PDFont font) throws IOException {
        int totalPages = document.getNumberOfPages();
        for (int i = 0; i < totalPages; i++) {
            PDPage page = document.getPage(i);
            String footer = messages.get("production.pdf.footer", i + 1, totalPages);
            String safe = pdfSafe(footer, font);
            try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                stream.setNonStrokingColor(0.42f, 0.45f, 0.50f);
                stream.beginText();
                stream.setFont(font, 8.5f);
                stream.newLineAtOffset(40f, 24f);
                stream.showText(safe);
                stream.endText();
            }
        }
    }

    static String pdfSafe(String text, PDFont font) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ');
        StringBuilder sb = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); ) {
            int cp = normalized.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\n') {
                sb.append('\n');
                continue;
            }
            if (Character.isISOControl(cp)) {
                continue;
            }
            String ch = new String(Character.toChars(cp));
            try {
                font.encode(ch);
                sb.append(ch);
            } catch (IllegalArgumentException | IOException ex) {
                sb.append('?');
            }
        }
        return sb.toString();
    }

    private static final class PdfWriter {
        private static final float MARGIN = 40f;
        private static final float BOTTOM_MARGIN = 48f;
        private static final float PAGE_WIDTH = PDRectangle.A4.getWidth();
        private static final float PAGE_HEIGHT = PDRectangle.A4.getHeight();
        private static final float CONTENT_WIDTH = PAGE_WIDTH - 2 * MARGIN;

        private final PDDocument document;
        private final PDFont regular;
        private final PDFont bold;
        private PDPageContentStream stream;
        private float y;

        PdfWriter(PDDocument document, PDFont regular, PDFont bold) throws IOException {
            this.document = document;
            this.regular = regular;
            this.bold = bold;
            newPage();
        }

        private void newPage() throws IOException {
            closeCurrent();
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            stream = new PDPageContentStream(document, page);
            y = PAGE_HEIGHT - MARGIN;
        }

        void ensureSpace(float neededHeight) throws IOException {
            if (y - neededHeight < BOTTOM_MARGIN) {
                newPage();
            }
        }

        void gap(float height) {
            y -= height;
        }

        void drawRule() throws IOException {
            ensureSpace(4f);
            stream.setStrokingColor(0.82f, 0.85f, 0.88f);
            stream.setLineWidth(0.75f);
            stream.moveTo(MARGIN, y);
            stream.lineTo(PAGE_WIDTH - MARGIN, y);
            stream.stroke();
        }

        void writeHeading(String text, float size) throws IOException {
            writeText(text, size, 0f, true);
        }

        void writeOrderBanner(String text) throws IOException {
            float fontSize = 10.5f;
            List<String> lines = wrap(pdfSafe(text, bold), bold, fontSize, CONTENT_WIDTH - 12f);
            float lineHeight = fontSize * 1.35f;
            float boxHeight = lines.size() * lineHeight + 10f;
            ensureSpace(boxHeight + 4f);
            float boxBottom = y - boxHeight;
            stream.setNonStrokingColor(0.94f, 0.96f, 0.96f);
            stream.addRect(MARGIN, boxBottom, CONTENT_WIDTH, boxHeight);
            stream.fill();
            stream.setStrokingColor(0.78f, 0.82f, 0.84f);
            stream.setLineWidth(0.6f);
            stream.addRect(MARGIN, boxBottom, CONTENT_WIDTH, boxHeight);
            stream.stroke();

            stream.setNonStrokingColor(0.11f, 0.14f, 0.18f);
            float textY = y - 5f - fontSize;
            for (String line : lines) {
                stream.beginText();
                stream.setFont(bold, fontSize);
                stream.newLineAtOffset(MARGIN + 6f, textY);
                stream.showText(line);
                stream.endText();
                textY -= lineHeight;
            }
            y = boxBottom;
        }

        void writeText(String rawText, float fontSize, float indent, boolean isBold) throws IOException {
            PDFont font = isBold ? bold : regular;
            float maxWidth = Math.max(80f, CONTENT_WIDTH - indent);
            List<String> lines = wrap(pdfSafe(rawText, font), font, fontSize, maxWidth);
            float lineHeight = fontSize * 1.35f;
            for (String line : lines) {
                ensureSpace(lineHeight + 2f);
                stream.setNonStrokingColor(0.12f, 0.14f, 0.17f);
                stream.beginText();
                stream.setFont(font, fontSize);
                stream.newLineAtOffset(MARGIN + indent, y - fontSize);
                stream.showText(line);
                stream.endText();
                y -= lineHeight;
            }
        }

        void closeCurrent() throws IOException {
            if (stream != null) {
                stream.close();
                stream = null;
            }
        }

        private static List<String> wrap(String text, PDFont font, float fontSize, float maxWidth) throws IOException {
            List<String> lines = new ArrayList<>();
            if (text.isEmpty()) {
                lines.add("");
                return lines;
            }
            for (String paragraph : text.split("\n", -1)) {
                if (paragraph.isEmpty()) {
                    lines.add("");
                    continue;
                }
                String[] words = paragraph.split(" ", -1);
                StringBuilder current = new StringBuilder();
                for (String word : words) {
                    String candidate = current.isEmpty() ? word : current + " " + word;
                    if (width(candidate, font, fontSize) <= maxWidth) {
                        current.setLength(0);
                        current.append(candidate);
                    } else {
                        if (!current.isEmpty()) {
                            lines.add(current.toString());
                            current.setLength(0);
                        }
                        if (width(word, font, fontSize) <= maxWidth) {
                            current.append(word);
                        } else {
                            StringBuilder chunk = new StringBuilder();
                            for (int i = 0; i < word.length(); i++) {
                                char c = word.charAt(i);
                                if (!chunk.isEmpty() && width(chunk.toString() + c, font, fontSize) > maxWidth) {
                                    lines.add(chunk.toString());
                                    chunk.setLength(0);
                                }
                                chunk.append(c);
                            }
                            current.append(chunk);
                        }
                    }
                }
                lines.add(current.toString());
            }
            return lines;
        }

        private static float width(String text, PDFont font, float fontSize) throws IOException {
            return font.getStringWidth(text) / 1000f * fontSize;
        }
    }
}
