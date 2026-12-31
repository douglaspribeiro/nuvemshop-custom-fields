package br.com.nuvemcustomfields.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * CSRF defense for the merchant admin, whose session cookie is SameSite=None
 * (required for the Nuvemshop iframe embed).
 *
 * Modern browsers always send Origin on cross-site form POSTs, so a present
 * Origin/Referer that does not match this application is rejected. Requests
 * without either header (non-browser clients) are left to the session check,
 * and fetch calls carrying the custom X-NCF-Action header are accepted because
 * a cross-site form cannot set custom headers.
 */
@Component
public class AdminCsrfInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String method = request.getMethod();
        if ("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method)) {
            return true;
        }
        String source = request.getHeader("Origin");
        if (source == null) source = request.getHeader("Referer");
        if (source == null) {
            return true;
        }
        if (BackofficeSessionInterceptor.sameOrigin(request)) {
            return true;
        }
        response.sendError(HttpServletResponse.SC_FORBIDDEN, "Origem inválida.");
        return false;
    }
}
