package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.finance.FinancialLedger;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Filter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.InvalidFilter;
import br.com.nuvemcustomfields.i18n.Messages;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;

@Controller
@RequestMapping("/backoffice/reports/chargeback-evidence")
public class ChargebackEvidenceController {
    private static final String VIEW = "backoffice/chargeback-evidence";

    private final ChargebackEvidenceService evidence;
    private final Messages messages;

    public ChargebackEvidenceController(ChargebackEvidenceService evidence, Messages messages) {
        this.evidence = evidence;
        this.messages = messages;
    }

    @ModelAttribute
    void prepare(@RequestAttribute(name = BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE, required = false) Operator operator,
                 HttpSession session, HttpServletResponse response, Model model) {
        response.setHeader("Cache-Control", "no-store");
        if (operator == null || operator.role() != Role.ADMIN
                || Boolean.TRUE.equals(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        model.addAttribute("providers", PaymentProviderType.values());
        model.addAttribute("environments", PaymentEnvironment.values());
    }

    @GetMapping
    String page() {
        return VIEW;
    }

    @PostMapping
    String search(@RequestParam(defaultValue = "") String storeId, @RequestParam(defaultValue = "") String provider,
                  @RequestParam(defaultValue = "") String environment, @RequestParam(defaultValue = "") String charge,
                  @RequestParam(defaultValue = "") String from,
                  @RequestParam(defaultValue = "") String to, Model model) {
        Filter filter = filter(storeId, provider, environment, charge, from, to);
        model.addAttribute("filter", filter);
        model.addAttribute("result", evidence.find(filter));
        return VIEW;
    }

    @PostMapping(value = "/export.json", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Export> export(@RequestParam(defaultValue = "") String storeId, @RequestParam(defaultValue = "") String provider,
                                  @RequestParam(defaultValue = "") String environment, @RequestParam(defaultValue = "") String charge,
                                  @RequestParam(defaultValue = "") String from,
                                  @RequestParam(defaultValue = "") String to) {
        Filter filter = filter(storeId, provider, environment, charge, from, to);
        var result = evidence.find(filter);
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=chargeback-evidence.json")
                .header("X-Content-Type-Options", "nosniff")
                .body(new Export(filter.storeId(), filter.provider(), filter.environment(), FinancialLedger.hash(filter.charge()),
                        filter.from(), filter.to(), "UTC", result,
                        messages.get("chargeback.scope"),
                        labels(ChargebackEvidence.Source.values(), "source"),
                        labels(ChargebackEvidence.DateBasis.values(), "basis"),
                        labels(result.gaps().toArray(ChargebackEvidence.Gap[]::new), "gap"),
                        new TriageLabels(messages.get("chargeback.triage.title"), messages.get("chargeback.triage.guidance"),
                                labels(ChargebackEvidence.Movement.values(), "triage.movement"))));
    }

    @ExceptionHandler(InvalidFilter.class)
    String invalid(InvalidFilter failure, HttpServletResponse response, Model model) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        model.addAttribute("providers", PaymentProviderType.values());
        model.addAttribute("environments", PaymentEnvironment.values());
        model.addAttribute("errorKey", "chargeback.error." + failure.getMessage());
        return VIEW;
    }

    private static Filter filter(String storeId, String provider, String environment, String charge,
                                 String from, String to) {
        LocalDate start;
        LocalDate end;
        try {
            if (!from.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || !to.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new InvalidFilter("dates");
            }
            start = LocalDate.parse(from);
            end = LocalDate.parse(to);
        } catch (DateTimeParseException ex) {
            throw new InvalidFilter("dates");
        }
        long id;
        PaymentProviderType gateway;
        PaymentEnvironment paymentEnvironment;
        try {
            id = Long.parseLong(storeId);
            gateway = PaymentProviderType.valueOf(provider);
            paymentEnvironment = PaymentEnvironment.valueOf(environment);
        } catch (IllegalArgumentException ex) {
            throw new InvalidFilter("filter");
        }
        return new Filter(id, gateway, paymentEnvironment, charge, start, end);
    }

    private List<Label> labels(Enum<?>[] values, String group) {
        return Arrays.stream(values)
                .map(value -> new Label(value.name(), messages.get("chargeback." + group + "." + value.name())))
                .toList();
    }

    record Label(String code, String description) {}
    record TriageLabels(String title, String guidance, List<Label> movements) {}
    record Export(long storeId, PaymentProviderType provider, PaymentEnvironment environment, String chargeReferenceSha256,
                  LocalDate from, LocalDate to, String timeZone,
                  ChargebackEvidenceService.Result evidence, String scope, List<Label> sources,
                  List<Label> dateBases, List<Label> gaps, TriageLabels triage) {}
}
