package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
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

    CashbackWebhookOperationsController(CashbackOAuth oauth, CashbackOrderQueue queue,
            CashbackWebhookProvisions provisions) {
        this.oauth = oauth;
        this.queue = queue;
        this.provisions = provisions;
    }

    @GetMapping(BASE)
    ResponseEntity<Operations> operations(@PathVariable long store, @PathVariable long generation,
            HttpServletRequest request) {
        var operator = authorizedOperator(request);
        if (operator == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        var summary = queue.operations(store, generation);
        if (summary.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        var session = request.getSession(false);
        CsrfToken token = session.getAttribute(CSRF) instanceof CsrfToken stored && stored.belongsTo(operator)
                ? stored : new CsrfToken(operator.id(), operator.version(), UUID.randomUUID().toString());
        session.setAttribute(CSRF, token);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Operations(token.value(), summary.get(),
                        provisions.progress(store, generation).orElse(null)));
    }

    @PostMapping(BASE + "/{job}/reprocess")
    ResponseEntity<Void> replay(@PathVariable long store, @PathVariable long generation, @PathVariable long job,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestParam CashbackOrderQueue.ReplayReason reason, HttpServletRequest request) {
        var operator = authorizedOperator(request);
        if (operator == null || !validCsrf(request.getSession(false), operator, csrf)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return queue.replay(store, generation, job, operator.username(), reason)
                ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @PostMapping(BASE + "/registration/reprocess")
    ResponseEntity<Void> replayRegistration(@PathVariable long store, @PathVariable long generation,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestParam CashbackOrderQueue.ReplayReason reason, HttpServletRequest request) {
        var operator = authorizedOperator(request);
        if (operator == null || !validCsrf(request.getSession(false), operator, csrf)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return provisions.replay(store, generation, operator.username(), reason)
                ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    private boolean validCsrf(HttpSession session, Operator operator, String csrf) {
        return session.getAttribute(CSRF) instanceof CsrfToken token
                && token.belongsTo(operator) && token.value().equals(csrf);
    }

    private Operator authorizedOperator(HttpServletRequest request) {
        return request.getSession(false) != null
                && request.getAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) instanceof Operator operator
                && operator.active() && operator.role() == Role.ADMIN
                && oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())
                ? operator : null;
    }

    private record CsrfToken(long operatorId, long operatorVersion, String value) implements Serializable {
        boolean belongsTo(Operator operator) {
            return operator.id() == operatorId && operator.version() == operatorVersion;
        }
    }

    record Operations(String csrf, CashbackOrderQueue.Operations summary,
            CashbackWebhookProvisions.Progress registration) {}
}
