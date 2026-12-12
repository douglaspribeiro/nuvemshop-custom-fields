package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.service.ExternalMercadoPagoLinkService;
import br.com.nuvemcustomfields.service.ExternalMercadoPagoLinkService.Conflict;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
@RequestMapping("/backoffice/nc-41/mercado-pago")
public class BackofficeExternalMercadoPagoController {
    private static final String FORM_TOKEN = "nc41FormToken";
    private static final String PREVIEW = "redirect:/backoffice/nc-41/mercado-pago";
    private final ExternalMercadoPagoLinkService links;

    public BackofficeExternalMercadoPagoController(ExternalMercadoPagoLinkService links) {
        this.links = links;
    }

    @GetMapping
    public String preview(@RequestParam(defaultValue = ExternalMercadoPagoLinkService.DEMO_CONTRACT_ID) String contract,
                          HttpSession session, HttpServletResponse response, Model model) {
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("demoStoreId", LocalHomologationGuard.STORE_ID);
        model.addAttribute("contractId", contract);
        try {
            model.addAttribute("preview", links.preview(LocalHomologationGuard.STORE_ID, contract));
            if (!(session.getAttribute(FORM_TOKEN) instanceof UUID)) {
                session.setAttribute(FORM_TOKEN, UUID.randomUUID());
            }
            model.addAttribute("formToken", session.getAttribute(FORM_TOKEN));
        } catch (Conflict ex) {
            model.addAttribute("error", ex.getMessage());
        }
        return "backoffice/external-mercado-pago";
    }

    @PostMapping("/link")
    public String link(@RequestParam String contract, @RequestParam UUID token, HttpSession session,
                       @RequestAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) Operator operator,
                       RedirectAttributes flash) {
        requireToken(token, session);
        try {
            var result = links.link(LocalHomologationGuard.STORE_ID, contract, operator.username());
            flash.addFlashAttribute("message", result == ExternalMercadoPagoLinkService.Result.LINKED
                    ? "Vínculo fictício registrado." : "O vínculo fictício já estava registrado.");
        } catch (Conflict ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return PREVIEW;
    }

    @PostMapping("/unlink")
    public String unlink(@RequestParam String contract, @RequestParam UUID token, HttpSession session,
                         @RequestAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) Operator operator,
                         RedirectAttributes flash) {
        requireToken(token, session);
        try {
            var result = links.unlink(LocalHomologationGuard.STORE_ID, contract, operator.username());
            flash.addFlashAttribute("message", result == ExternalMercadoPagoLinkService.Result.UNLINKED
                    ? "Vínculo removido. A auditoria foi mantida." : "Não há vínculo fictício ativo.");
        } catch (Conflict ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return PREVIEW;
    }

    private static void requireToken(UUID token, HttpSession session) {
        if (!token.equals(session.getAttribute(FORM_TOKEN))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
