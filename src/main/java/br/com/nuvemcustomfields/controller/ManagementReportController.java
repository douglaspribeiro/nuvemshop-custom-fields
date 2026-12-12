package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.dto.SubscriptionReportSelection;
import br.com.nuvemcustomfields.dto.SubscriptionReportSelection.Axis;
import br.com.nuvemcustomfields.dto.SubscriptionReportSelection.Period;
import br.com.nuvemcustomfields.service.ManagementReportService;
import br.com.nuvemcustomfields.service.PlanPerformanceReportService;
import br.com.nuvemcustomfields.service.BuyerStorageUsageService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;

@Controller
public class ManagementReportController {
    private static final String NOT_INFORMED = "Não informado";
    private static final String PAYOUT_UNAVAILABLE = "Não disponível no sistema";
    private static final List<String> SUBSCRIPTION_COLUMNS = List.of("Loja ID", "Loja", "Plano atribuído",
            "Plano da assinatura", "Origem", "Ambiente", "Contrato", "Status da assinatura", "Acesso",
            "Valor contratado", "Pagamento ID", "Status do pagamento", "Valor confirmado do pagamento",
            "Data do pagamento", "Próxima cobrança registrada", "Última sincronização", "Elegibilidade MRR",
            "Motivo MRR", "Repasse líquido");
    private final ManagementReportService management;
    private final PlanPerformanceReportService performance;
    private final BuyerStorageUsageService uploads;
    public ManagementReportController(ManagementReportService management, PlanPerformanceReportService performance,
                                      BuyerStorageUsageService uploads) {
        this.management = management;
        this.performance = performance;
        this.uploads = uploads;
    }

    @GetMapping("/backoffice/reports")
    public String reports(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "NEXT_CHARGE") Axis subscriptionAxis,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate subscriptionFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate subscriptionTo,
            Model model, HttpServletResponse response) {
        var range = range(from, to);
        var period = subscriptionPeriod(subscriptionAxis, subscriptionFrom, subscriptionTo);
        var report = management.report();
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("report", report);
        model.addAttribute("performance", performance.report(range[0], range[1]));
        model.addAttribute("uploads", uploads.report());
        model.addAttribute("subscriptionSelection", SubscriptionReportSelection.from(report.subscriptions(), period));
        model.addAttribute("subscriptionAxes", Axis.values());
        return "backoffice/reports";
    }

    @GetMapping("/backoffice/reports/subscriptions.csv")
    public void exportSubscriptions(@RequestParam(defaultValue = "NEXT_CHARGE") Axis subscriptionAxis,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate subscriptionFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate subscriptionTo,
            HttpServletResponse response) throws IOException {
        var period = subscriptionPeriod(subscriptionAxis, subscriptionFrom, subscriptionTo);
        var selection = SubscriptionReportSelection.from(management.report().subscriptions(), period);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=assinaturas.csv");
        var writer = response.getWriter();
        writer.write("\uFEFFTipo;Data de referência;De;Até;Moeda;MRR estimado;"
                + String.join(";", SUBSCRIPTION_COLUMNS) + "\r\n");
        for (var row : selection.rows()) {
            writeSubscriptionRow(writer, period, "Assinatura", row.currency(), row.mrrAmount(),
                    List.of(row.id() == null ? NOT_INFORMED : row.id().toString(), row.name(), row.plan(),
                            row.subscriptionPlan(), row.source(), row.environment(), row.subscriptionId(),
                            row.status(), row.access(), row.amount(), row.paymentId(), row.paymentStatus(),
                            NOT_INFORMED, NOT_INFORMED, row.nextPayment(), row.lastSynced(),
                            row.eligible() ? "Elegível" : "Excluída", row.mrrReason(), PAYOUT_UNAVAILABLE));
        }
        for (var total : selection.mrrByCurrency().entrySet()) {
            writeSubscriptionRow(writer, period, "Total da seleção", total.getKey(), total.getValue(), List.of());
        }
    }

    private static void writeSubscriptionRow(PrintWriter writer, Period period, String type, String currency,
                                             BigDecimal mrr, List<String> details) {
        writer.write(String.join(";", cell(type), cell(period.axis().getLabel()),
                cell(period.from() == null ? "" : period.from().toString()),
                cell(period.to() == null ? "" : period.to().toString()), cell(currency),
                mrr == null ? "" : mrr.toPlainString()));
        for (String detail : details) {
            writer.write(";" + cell(detail));
        }
        writer.write(";".repeat(SUBSCRIPTION_COLUMNS.size() - details.size()) + "\r\n");
    }

    private static Period subscriptionPeriod(Axis axis, LocalDate from, LocalDate to) {
        if (from != null && to != null && to.isBefore(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A data final das assinaturas deve ser igual ou posterior à inicial.");
        }
        return new Period(axis, from, to);
    }

    @GetMapping("/backoffice/reports/free.csv")
    public void export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletResponse response) throws IOException {
        var range = range(from, to);
        var report = performance.report(range[0], range[1]);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=lojas-gratuitas.csv");
        var writer = response.getWriter();
        writer.write("\uFEFFID;Loja;Plano atual;Produtos habilitados;Pedidos personalizados;Itens personalizados;Histórico;Início;Fim\r\n");
        for (var row : report.freeDetails()) {
            writer.write(row.id() + ";" + cell(row.name()) + ";" + cell(row.plan().getDisplayName()) + ";"
                    + row.products() + ";" + (row.synced() ? row.orders() : "") + ";" + (row.synced() ? row.items() : "") + ";" + cell(row.salesStatus())
                    + ";" + report.from() + ";" + report.to() + "\r\n");
        }
    }

    private static String cell(String value) {
        String text = value == null ? "" : value;
        String leading = text.stripLeading();
        if (!leading.isEmpty() && "=+@-".indexOf(leading.charAt(0)) >= 0) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private static LocalDate[] range(LocalDate from, LocalDate to) {
        LocalDate end = to == null ? LocalDate.now(ZoneId.of("America/Sao_Paulo")) : to;
        LocalDate start = from == null ? end.minusDays(29) : from;
        if (end.isBefore(start) || end.equals(LocalDate.MAX))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A data final deve ser igual ou posterior à inicial.");
        return new LocalDate[]{start, end};
    }
}
