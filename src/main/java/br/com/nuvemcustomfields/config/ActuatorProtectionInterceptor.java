package br.com.nuvemcustomfields.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Protects sensitive actuator endpoints (metrics/prometheus), whose tags can
 * identify stores. Access requires the X-Actuator-Token header matching
 * ACTUATOR_TOKEN; without a configured token only loopback callers pass.
 * Health/info stay public for probes.
 */
@Component
public class ActuatorProtectionInterceptor implements HandlerInterceptor {

    private final String token;

    public ActuatorProtectionInterceptor(@Value("${management.actuator-token:}") String token) {
        this.token = token == null ? "" : token;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!token.isBlank()) {
            String presented = request.getHeader("X-Actuator-Token");
            if (presented != null && MessageDigest.isEqual(
                    token.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        } else if (isLoopback(request.getRemoteAddr())) {
            return true;
        }
        response.sendError(HttpServletResponse.SC_FORBIDDEN, "Acesso restrito.");
        return false;
    }

    static boolean isLoopback(String address) {
        return "127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address);
    }
}
