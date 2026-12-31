package br.com.nuvemcustomfields.cashback;

import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * One-click unsubscribe for buyer cashback e-mail (RFC 8058).
 *
 * <p>Always registered — even with notifications/transport disabled — so a
 * link in an already-delivered e-mail keeps working. GET only confirms
 * (scanners and link previews must not unsubscribe anyone); POST performs the
 * suppression. The token is opaque, only its hash is stored, and the response
 * never reveals the address or whether it was already suppressed.
 */
@RestController
class CashbackNotificationUnsubscribeController {
    private static final String CONFIRM = """
            <!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
            <title>Descadastrar e-mails de cashback</title></head><body>
            <p>Confirmar o descadastro dos e-mails de cashback?</p>
            <form method="post"><button type="submit">Descadastrar</button></form>
            </body></html>""";
    private static final String DONE = """
            <!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
            <title>Descadastro confirmado</title></head><body>
            <p>Descadastro confirmado. Você não receberá mais e-mails de cashback.</p>
            </body></html>""";
    private static final String INVALID = """
            <!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
            <title>Link indisponível</title></head><body>
            <p>Link inválido ou indisponível.</p></body></html>""";

    private final CashbackNotificationSuppressions suppressions;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    CashbackNotificationUnsubscribeController(CashbackNotificationSuppressions suppressions) {
        this(suppressions, Clock.systemUTC());
    }

    CashbackNotificationUnsubscribeController(CashbackNotificationSuppressions suppressions, Clock clock) {
        this.suppressions = suppressions;
        this.clock = clock;
    }

    @ModelAttribute
    void privacy(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setHeader("Content-Security-Policy",
                "default-src 'none'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
    }

    @GetMapping(CashbackNotificationSesTransport.UNSUBSCRIBE_PATH)
    ResponseEntity<String> confirm(@RequestParam(required = false) String token) {
        return page(HttpStatus.OK, CONFIRM);
    }

    @PostMapping(CashbackNotificationSesTransport.UNSUBSCRIBE_PATH)
    ResponseEntity<String> unsubscribe(@RequestParam(required = false) String token) {
        return suppressions.unsubscribe(token, clock.instant())
                ? page(HttpStatus.OK, DONE)
                : page(HttpStatus.NOT_FOUND, INVALID);
    }

    private static ResponseEntity<String> page(HttpStatus status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.TEXT_HTML).body(body);
    }
}
