package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import br.com.nuvemcustomfields.dto.DashboardSummary;
import br.com.nuvemcustomfields.entity.OrderProductionStatus.State;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.BuyerUploadLedger;
import br.com.nuvemcustomfields.service.OrderProductionExportService;
import br.com.nuvemcustomfields.service.OrderProductionService;
import br.com.nuvemcustomfields.service.ReportService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

@Controller
public class PersonalizedOrdersExportController {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    private static final String XLSX_MEDIA_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final AdminStoreService stores;
    private final ReportService reports;
    private final Messages messages;
    private final OrderProductionService production;
    private final OrderProductionExportService exporter;

    public PersonalizedOrdersExportController(AdminStoreService stores, ReportService reports, Messages messages,
                                              OrderProductionService production, OrderProductionExportService exporter) {
        this.stores = stores;
        this.reports = reports;
        this.messages = messages;
        this.production = production;
        this.exporter = exporter;
    }

    @GetMapping("/admin/dashboard/export.csv")
    public void exportCsv(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) List<Long> orderId,
            HttpSession session,
            HttpServletResponse response
    ) throws IOException {
        if (orderId != null && (orderId.isEmpty() || orderId.stream().anyMatch(id -> id == null || id <= 0))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Store store = stores.requireCurrentStore(session);
        boolean hasUltraFilter = (from != null && !from.isBlank())
                || (to != null && !to.isBlank())
                || (status != null && !status.isBlank());
        boolean eligible = OrderProductionService.allowed(store);
        if (!eligible && hasUltraFilter) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, messages.get("production.upgrade"));
        }
        if (hasUltraFilter) releaseFlags.requireProduction();
        boolean ultraProduction = eligible && releaseFlags.enabled(
                GlobalReleaseFlags.Flag.ULTRA_PRODUCTION);
        if (!ultraProduction || orderId != null) {
            var summary = orderId == null ? reports.dashboard(store) : reports.dashboardForOrders(store, orderId);
            exportLegacyCsv(summary, response);
            return;
        }
        var window = OrderProductionService.parseWindow(from, to);
        var stateFilter = OrderProductionService.parseStatus(status);
        var orders = production.list(store, window, stateFilter);
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=pedidos-personalizados.csv");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        exporter.writeCsv(orders, response.getWriter());
    }

    @GetMapping("/admin/dashboard/export.xlsx")
    public void exportXlsx(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            HttpSession session,
            HttpServletResponse response
    ) throws IOException {
        Store store = stores.requireCurrentStore(session);
        OrderProductionService.requireUltra(store);
        releaseFlags.requireProduction();
        var window = OrderProductionService.parseWindow(from, to);
        var stateFilter = OrderProductionService.parseStatus(status);
        var orders = production.list(store, window, stateFilter);
        response.setContentType(XLSX_MEDIA_TYPE);
        response.setHeader("Content-Disposition", "attachment; filename=pedidos-producao.xlsx");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        exporter.writeXlsx(store, orders, response.getOutputStream());
    }

    @GetMapping("/admin/dashboard/export.pdf")
    public void exportPdf(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            HttpSession session,
            HttpServletResponse response
    ) throws IOException {
        Store store = stores.requireCurrentStore(session);
        OrderProductionService.requireUltra(store);
        releaseFlags.requireProduction();
        var window = OrderProductionService.parseWindow(from, to);
        var stateFilter = OrderProductionService.parseStatus(status);
        var orders = production.list(store, window, stateFilter);
        response.setContentType(MediaType.APPLICATION_PDF_VALUE);
        response.setHeader("Content-Disposition", "attachment; filename=folha-producao.pdf");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        exporter.writePdf(store, window, stateFilter, orders, response.getOutputStream());
    }

    @GetMapping("/admin/dashboard/export-files.zip")
    public void exportZip(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            @RequestParam(name = "orderId", required = false) List<Long> orderIds,
            HttpSession session,
            HttpServletResponse response
    ) throws IOException {
        Store store = stores.requireCurrentStore(session);
        OrderProductionService.requireUltra(store);
        releaseFlags.requireProduction();
        var window = OrderProductionService.parseWindow(from, to);
        var stateFilter = OrderProductionService.parseStatus(status);
        var orders = production.list(store, window, stateFilter);
        var prepared = exporter.prepareZip(store, orders, orderIds);
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition", "attachment; filename=arquivos-producao.zip");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "sandbox");
        exporter.streamZip(prepared, response.getOutputStream());
    }

    @PostMapping("/admin/dashboard/orders/{orderId}/status")
    public Object updateStatus(
            @PathVariable long orderId,
            @RequestParam String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String filterStatus,
            HttpSession session,
            HttpServletRequest request,
            RedirectAttributes redirectAttributes
    ) {
        Store store = stores.requireCurrentStore(session);
        OrderProductionService.requireUltra(store);
        releaseFlags.requireProduction();
        State targetState = OrderProductionService.requireStatus(status);
        var updated = production.update(store, orderId, targetState);

        if (wantsJson(request)) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of(
                            "orderId", updated.orderId(),
                            "status", updated.status().name(),
                            "label", messages.get(updated.status().messageKey()),
                            "updatedAt", updated.updatedAt().toString()
                    ));
        }

        redirectAttributes.addFlashAttribute("productionMessage", messages.get("production.status.saved"));
        UriComponentsBuilder redirect = UriComponentsBuilder.fromPath("/admin/dashboard");
        if (from != null && !from.isBlank()) {
            redirect.queryParam("from", from.strip());
        }
        if (to != null && !to.isBlank()) {
            redirect.queryParam("to", to.strip());
        }
        if (filterStatus != null && !filterStatus.isBlank()) {
            redirect.queryParam("status", filterStatus.strip());
        }
        return "redirect:" + redirect.build().toUriString();
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleStatusException(ResponseStatusException error) {
        String reason = error.getReason();
        String message = localizeReason(reason);
        return ResponseEntity.status(error.getStatusCode())
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "error", message,
                        "code", reason == null ? "" : reason
                ));
    }

    @ExceptionHandler(BuyerUploadLedger.Rejected.class)
    public ResponseEntity<Map<String, String>> rejectedUpload(BuyerUploadLedger.Rejected error) {
        String code = error.getMessage();
        HttpStatus status = switch (code) {
            case "upload.rate.limit" -> HttpStatus.TOO_MANY_REQUESTS;
            case "upload.archive.limit" -> HttpStatus.PAYLOAD_TOO_LARGE;
            case "upload.not.found", "upload.not.ordered" -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.BAD_REQUEST;
        };
        String messageKey = switch (code) {
            case "upload.rate.limit" -> "production.busy";
            case "upload.not.found", "upload.not.ordered" -> "production.zip.empty";
            default -> "production.zip.limit";
        };
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("error", messages.get(messageKey), "code", code));
    }

    private String localizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return messages.get("admin.dashboard.orders.load_failed");
        }
        if (reason.startsWith("production.") || reason.startsWith("admin.dashboard.")) {
            try {
                return messages.get(reason);
            } catch (RuntimeException ignored) {
                return reason;
            }
        }
        return reason;
    }

    private void exportLegacyCsv(DashboardSummary summary, HttpServletResponse response) throws IOException {
        if (!summary.ordersAvailable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, messages.get("admin.dashboard.export.unavailable"));
        }
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=pedidos-personalizados.csv");
        response.setHeader("Cache-Control", "no-store");
        var out = response.getWriter();
        out.write('\uFEFF');
        out.write(List.of("order", "date", "item", "productId", "product", "quantity", "field", "answer").stream()
                .map(key -> OrderProductionExportService.csvCell(messages.get("admin.dashboard.export." + key)))
                .collect(Collectors.joining(";")) + "\r\n");
        for (var order : summary.personalizedOrders()) {
            for (var item : order.items()) {
                for (var field : item.fieldGroups()) {
                    String answer = field.files().isEmpty()
                            ? field.value()
                            : field.files().stream().map(file -> file.name()).collect(Collectors.joining("; "));
                    out.write(List.of(
                                    String.valueOf(order.number()),
                                    order.createdAt(),
                                    String.valueOf(item.position()),
                                    item.productId(),
                                    item.name(),
                                    String.valueOf(item.quantity()),
                                    field.label(),
                                    answer)
                            .stream()
                            .map(OrderProductionExportService::csvCell)
                            .collect(Collectors.joining(";")) + "\r\n");
                }
            }
        }
    }

    private static boolean wantsJson(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        String requestedWith = request.getHeader("X-Requested-With");
        return (accept != null && accept.contains(MediaType.APPLICATION_JSON_VALUE))
                || "fetch".equalsIgnoreCase(requestedWith);
    }
}
