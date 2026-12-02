package br.com.nuvemcustomfields.complements;

import br.com.nuvemcustomfields.dto.WebhookPayload;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.view.RedirectView;

@Controller
public class ComplementEntryController {
    private final ComplementInstallations installations;
    private final ObjectMapper objectMapper;

    public ComplementEntryController(ComplementInstallations installations, ObjectMapper objectMapper) {
        this.installations = installations;
        this.objectMapper = objectMapper;
    }

    @GetMapping({"/complementos", "/complementos/"})
    public String landing(Model model) {
        installations.authorizationUrl().ifPresent(url -> model.addAttribute("complementInstallUrl", url));
        return "public/complements-landing";
    }

    @GetMapping({"/complementos/privacidade", "/complementos/privacidade/"})
    public String privacy() {
        return "public/complements-privacy";
    }

    @GetMapping("/complements/oauth/callback")
    public RedirectView callback(@RequestParam String code, HttpServletRequest request) {
        long storeId = installations.install(code);
        var priorSession = request.getSession(false);
        if (priorSession != null) priorSession.invalidate();
        request.getSession().setAttribute(ComplementInstallations.SESSION_KEY, storeId);
        return new RedirectView(ComplementInstallations.PANEL_PATH);
    }

    @PostMapping("/webhooks/complements")
    public ResponseEntity<Void> webhook(
            @RequestHeader(name = "x-linkedstore-hmac-sha256", required = false) String signature,
            @RequestBody String body) throws com.fasterxml.jackson.core.JsonProcessingException {
        if (!installations.validWebhook(body, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        var event = objectMapper.readValue(body, WebhookPayload.class);
        if ("app/uninstalled".equals(event.event()) && event.storeId() != null) {
            if (!installations.matchesWebhookApp(event.id())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            installations.uninstall(event.storeId());
        }
        return ResponseEntity.noContent().build();
    }
}
