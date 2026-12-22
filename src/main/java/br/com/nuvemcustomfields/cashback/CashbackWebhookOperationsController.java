package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.properties.BackofficeProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = {"cashback.oauth.enabled", "cashback.webhooks.enabled"}, havingValue = "true")
class CashbackWebhookOperationsController {
    private static final String BASE = "/backoffice/cashback/{store}/{generation}/webhooks";
    private static final String CSRF = "cashbackWebhookOperationsCsrf";
    private final CashbackOAuth oauth;
    private final CashbackOrderQueue queue;
    private final CashbackWebhookProvisions provisions;
    private final BackofficeProperties operator;

    CashbackWebhookOperationsController(CashbackOAuth oauth, CashbackOrderQueue queue,
            CashbackWebhookProvisions provisions, BackofficeProperties operator) {
        this.oauth = oauth;
        this.queue = queue;
        this.provisions = provisions;
        this.operator = operator;
    }

    @GetMapping(BASE)
    ResponseEntity<Operations> operations(@PathVariable long store, @PathVariable long generation,
            HttpServletRequest request) {
        var session = authorized(request);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        var summary = queue.operations(store, generation);
        if (summary.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        if (!(session.getAttribute(CSRF) instanceof String)) {
            session.setAttribute(CSRF, UUID.randomUUID().toString());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Operations((String) session.getAttribute(CSRF), summary.get(),
                        provisions.progress(store, generation).orElse(null)));
    }

    @PostMapping(BASE + "/{job}/reprocess")
    ResponseEntity<Void> replay(@PathVariable long store, @PathVariable long generation, @PathVariable long job,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestParam CashbackOrderQueue.ReplayReason reason, HttpServletRequest request) {
        if (!validCsrf(request, csrf)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return queue.replay(store, generation, job, operator.username(), reason)
                ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @PostMapping(BASE + "/registration/reprocess")
    ResponseEntity<Void> replayRegistration(@PathVariable long store, @PathVariable long generation,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestParam CashbackOrderQueue.ReplayReason reason, HttpServletRequest request) {
        if (!validCsrf(request, csrf)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return provisions.replay(store, generation, operator.username(), reason)
                ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    private boolean validCsrf(HttpServletRequest request, String csrf) {
        var session = authorized(request);
        return session != null && csrf != null && csrf.equals(session.getAttribute(CSRF));
    }

    private HttpSession authorized(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null && Boolean.TRUE.equals(session.getAttribute(BackofficeSessionInterceptor.SESSION_KEY))
                && oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort()) ? session : null;
    }

    record Operations(String csrf, CashbackOrderQueue.Operations summary,
            CashbackWebhookProvisions.Progress registration) {}
}
