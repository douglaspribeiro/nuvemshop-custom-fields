package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Instant;

import static br.com.nuvemcustomfields.config.BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE;

@Controller
public class BackofficeOperatorController {
    private final OperatorAccounts accounts;
    private final String appVersion;

    public BackofficeOperatorController(OperatorAccounts accounts, @Value("${APP_VERSION:dev}") String appVersion) {
        this.accounts = accounts;
        this.appVersion = appVersion;
    }

    @GetMapping("/backoffice/login")
    public String login(Model model) {
        model.addAttribute("appVersion", appVersion);
        return "backoffice/login";
    }

    @PostMapping("/backoffice/login")
    public String login(@RequestParam String username, @RequestParam String password, HttpServletRequest request,
                        RedirectAttributes flash) {
        Operator operator = accounts.authenticate(username, password, request.getRemoteAddr());
        if (operator == null) {
            flash.addFlashAttribute("error", "Não foi possível entrar. Verifique as credenciais ou tente mais tarde.");
            return "redirect:/backoffice/login";
        }
        HttpSession session = request.getSession();
        request.changeSessionId();
        BackofficeSessionInterceptor.establish(session, operator, Instant.now());
        return operator.role() == Role.ADMIN ? "redirect:/backoffice" : "redirect:/backoffice/support";
    }

    @PostMapping("/backoffice/logout")
    public String logout(@RequestAttribute(OPERATOR_ATTRIBUTE) Operator operator, HttpServletRequest request) {
        BackofficeSessionInterceptor.clearOperator(request.getSession(false));
        request.changeSessionId();
        accounts.audit(operator.id(), "LOGOUT", null, "SUCCESS");
        return "redirect:/backoffice/login";
    }

    @GetMapping("/backoffice/operators")
    public String operators(Model model) {
        model.addAttribute("operators", accounts.list());
        model.addAttribute("roles", Role.values());
        return "backoffice/operators";
    }

    @PostMapping("/backoffice/operators")
    public String create(@RequestAttribute(OPERATOR_ATTRIBUTE) Operator actor,
                         @RequestParam String username, @RequestParam Role role,
                         @RequestParam String password, RedirectAttributes flash) {
        return change(flash, () -> accounts.create(actor.id(), username, role, password));
    }

    @PostMapping("/backoffice/operators/{id}/access")
    public String update(@RequestAttribute(OPERATOR_ATTRIBUTE) Operator actor, @PathVariable long id,
                         @RequestParam Role role, @RequestParam(defaultValue = "false") boolean active,
                         RedirectAttributes flash) {
        return change(flash, () -> accounts.update(actor.id(), id, role, active));
    }

    @PostMapping("/backoffice/operators/{id}/password")
    public String reset(@RequestAttribute(OPERATOR_ATTRIBUTE) Operator actor, @PathVariable long id,
                        @RequestParam String password, RedirectAttributes flash) {
        return change(flash, () -> accounts.reset(actor.id(), id, password));
    }

    @PostMapping("/backoffice/operators/{id}/revoke")
    public String revoke(@RequestAttribute(OPERATOR_ATTRIBUTE) Operator actor, @PathVariable long id,
                         RedirectAttributes flash) {
        return change(flash, () -> accounts.revoke(actor.id(), id));
    }

    @GetMapping("/backoffice/operators/audit")
    public String audit(@RequestParam(defaultValue = "") String target, Model model) {
        String filter = target.strip();
        model.addAttribute("target", filter);
        model.addAttribute("events", filter.length() <= 180 ? accounts.events(filter.isEmpty() ? null : filter)
                : java.util.List.of());
        return "backoffice/operator-audit";
    }

    private static String change(RedirectAttributes flash, Runnable operation) {
        try {
            operation.run();
            flash.addFlashAttribute("message", "Alteração registrada.");
        } catch (DuplicateKeyException ex) {
            flash.addFlashAttribute("error", "Já existe um operador com esse usuário.");
        } catch (IllegalArgumentException ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/backoffice/operators";
    }
}
