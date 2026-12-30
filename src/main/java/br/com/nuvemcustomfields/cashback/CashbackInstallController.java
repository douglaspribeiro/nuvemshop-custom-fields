package br.com.nuvemcustomfields.cashback;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "cashback.oauth.enabled", havingValue = "true")
class CashbackInstallController {
    static final String COOKIE = "__Host-cashback-oauth";
    private static final String RETRY = "Não foi possível concluir a instalação. Abra novamente o link de teste.";
    private final CashbackOAuth oauth;
    private final CashbackPanelProperties panel;

    CashbackInstallController(CashbackOAuth oauth, CashbackPanelProperties panel) {
        this.oauth = oauth;
        this.panel = panel;
    }

    @GetMapping("/cashback/install")
    ResponseEntity<String> start(HttpServletRequest request) {
        var rejection = rejectRequest(request);
        if (rejection != null) {
            return rejection;
        }
        try {
            var attempt = oauth.begin();
            return reply(HttpStatus.SEE_OTHER).location(attempt.authorization())
                    .header(HttpHeaders.SET_COOKIE, cookie(attempt.browserNonce(), CashbackOAuth.ATTEMPT_LIFETIME))
                    .build();
        } catch (DataAccessException ex) {
            return reply(HttpStatus.SERVICE_UNAVAILABLE).body(RETRY);
        }
    }

    @GetMapping("/cashback/oauth/callback")
    ResponseEntity<String> callback(HttpServletRequest request) {
        var rejection = rejectRequest(request);
        if (rejection != null) {
            return rejection;
        }
        String code = singleParameter(request, "code");
        if (code == null || code.isBlank() || code.length() > 2048
                || request.getParameterMap().containsKey("error")) {
            return reply(HttpStatus.BAD_REQUEST).body(RETRY);
        }
        try {
            if (!oauth.claim(singleParameter(request, "state"), browserNonce(request))) {
                return reply(HttpStatus.BAD_REQUEST).body(RETRY);
            }
            var installation = oauth.install(code);
            if (panel.enabled()) {
                if (request.getSession(false) != null) {
                    request.changeSessionId();
                }
                request.getSession().setAttribute(CashbackPanelAccess.SESSION_KEY, installation);
                return reply(HttpStatus.SEE_OTHER)
                        .location(URI.create(request.getContextPath() + CashbackPanelAccess.OWN_PATH))
                        .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
            }
            return end(HttpStatus.OK, "Instalação de teste do Nuvem Cashback registrada.");
        } catch (CashbackOAuth.ExchangeFailed ex) {
            return end(HttpStatus.BAD_GATEWAY, RETRY);
        } catch (DataAccessException | TransactionException | IllegalStateException ex) {
            return end(HttpStatus.SERVICE_UNAVAILABLE, RETRY);
        }
    }

    private ResponseEntity<String> rejectRequest(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod())) {
            return reply(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "GET").build();
        }
        if (!oauth.matchesOrigin(request.isSecure(), request.getServerName(), request.getServerPort())) {
            return reply(HttpStatus.BAD_REQUEST).body("Abra o link de instalação HTTPS do ambiente de teste.");
        }
        return null;
    }

    private static String singleParameter(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values != null && values.length == 1 ? values[0] : null;
    }

    private static String browserNonce(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        String nonce = null;
        for (Cookie cookie : cookies) {
            if (COOKIE.equals(cookie.getName())) {
                if (nonce != null) {
                    return null;
                }
                nonce = cookie.getValue();
            }
        }
        return nonce;
    }

    private static ResponseEntity<String> end(HttpStatus status, String message) {
        return reply(status).header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).body(message);
    }

    private static ResponseEntity.BodyBuilder reply(HttpStatus status) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8));
    }

    private static String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(true)
                .path("/").sameSite("Lax").maxAge(maxAge).build().toString();
    }
}
