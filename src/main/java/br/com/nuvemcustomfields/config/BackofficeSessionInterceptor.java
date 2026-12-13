package br.com.nuvemcustomfields.config;

import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.entity.FeatureFlag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.io.Serializable;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

@Component
public class BackofficeSessionInterceptor implements HandlerInterceptor {
    private static final String OPERATOR_SESSION = "backofficeOperator";
    private static final String LAST_ACTIVE = "backofficeLastActive";
    private static final String PRIOR_STORE = "backofficePriorMerchantStore";
    private static final String PRIOR_COMPLEMENTS = "backofficePriorComplements";
    private static final String AUDIT = "backofficeAudit";
    private static final Duration IDLE_LIMIT = Duration.ofMinutes(30);
    private static final Duration ABSOLUTE_LIMIT = Duration.ofHours(8);
    private static final Set<String> SUPPORT_ROUTES = Set.of(
            "/backoffice/support", "/backoffice/support/{ticketId}",
            "/backoffice/support/{ticketId}/attachments/{attachmentId}");

    public static final String SESSION_KEY = "backofficeAuthenticated";
    public static final String STORE_MODE_SESSION_KEY = "backofficeStoreMode";
    public static final String STORE_MODE_STORE_ID_SESSION_KEY = "backofficeStoreModeStoreId";
    public static final String OPERATOR_ATTRIBUTE = "backofficeOperator";

    public record Login(long id, long version, Instant startedAt) implements Serializable {}
    private record Audit(long actor, String action, String target) {}

    private final OperatorAccounts accounts;

    public BackofficeSessionInterceptor(OperatorAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        HttpSession session = request.getSession(false);
        String path = request.getRequestURI().substring(request.getContextPath().length());
        String route = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        boolean backoffice = isBackofficePath(path) || isBackofficePath(route);
        boolean mode = storeMode(session);
        if (!backoffice && !mode) return true;

        boolean read = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
        if (backoffice) response.setHeader("Cache-Control", "no-store");
        if (backoffice && route.equals("/backoffice/login")) {
            if (read || sameOrigin(request)) return true;
            response.sendError(403);
            return false;
        }

        Instant now = Instant.now();
        Operator operator = validate(session, now);
        if (mode && (operator == null || operator.role() != Role.ADMIN || !validStoreMode(session))) {
            if (operator == null) clearOperator(session);
            else clearStoreMode(session, true);
            if (!backoffice && !independentMerchantEntry(path, request.getMethod())) {
                response.sendRedirect(request.getContextPath() + "/admin/embedded");
                return false;
            }
            mode = false;
        }
        if (!backoffice && !mode) return true;
        if (operator == null) {
            clearOperator(session);
            response.sendRedirect(request.getContextPath() + "/backoffice/login");
            return false;
        }
        request.setAttribute(OPERATOR_ATTRIBUTE, operator);
        String target = auditTarget(request, route, mode, session);
        boolean logout = route.equals("/backoffice/logout") && "POST".equals(request.getMethod());
        boolean allowedRole = operator.role() == Role.ADMIN || logout || read && SUPPORT_ROUTES.contains(route);
        if (!allowedRole || !read && !sameOrigin(request)) {
            accounts.audit(operator.id(), "ACCESS", target, "DENIED");
            response.sendError(403);
            return false;
        }
        if (handler instanceof HandlerMethod method) {
            touch(session, now);
            if (!logout) {
                var audit = new Audit(operator.id(), request.getMethod() + " "
                        + method.getBeanType().getSimpleName() + "." + method.getMethod().getName(), target);
                if (!read) accounts.audit(audit.actor(), audit.action(), audit.target(), "STARTED");
                request.setAttribute(AUDIT, audit);
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception failure) {
        if (request.getAttribute(AUDIT) instanceof Audit audit) {
            boolean rejected = failure != null || response.getStatus() >= 400
                    || request.getAttribute(RequestLoggingFilter.FAILURE) != null
                    || Boolean.TRUE.equals(request.getAttribute(RequestLoggingFilter.REJECTED));
            accounts.audit(audit.actor(), audit.action(), audit.target(), rejected ? "REJECTED" : "COMPLETED");
        }
    }

    private Operator validate(HttpSession session, Instant now) {
        if (session == null || !(session.getAttribute(OPERATOR_SESSION) instanceof Login login)
                || !(session.getAttribute(LAST_ACTIVE) instanceof Instant last)
                || !login.startedAt().plus(ABSOLUTE_LIMIT).isAfter(now)
                || !last.plus(IDLE_LIMIT).isAfter(now)) return null;
        Operator operator = accounts.current(login.id());
        return operator != null && operator.active() && operator.version() == login.version() ? operator : null;
    }

    public static void establish(HttpSession session, Operator operator, Instant now) {
        clearOperator(session);
        session.setAttribute(OPERATOR_SESSION, new Login(operator.id(), operator.version(), now));
        session.setAttribute(LAST_ACTIVE, now);
    }

    public static void clearOperator(HttpSession session) {
        if (session == null) return;
        clearStoreMode(session, true);
        session.removeAttribute(SESSION_KEY);
        session.removeAttribute(OPERATOR_SESSION);
        session.removeAttribute(LAST_ACTIVE);
        for (String attribute : java.util.Collections.list(session.getAttributeNames())) {
            if (attribute.startsWith("finance") || attribute.equals("planActionToken")) session.removeAttribute(attribute);
        }
    }

    private static void touch(HttpSession session, Instant now) {
        if (((Instant) session.getAttribute(LAST_ACTIVE)).plusSeconds(30).isBefore(now)) {
            session.setAttribute(LAST_ACTIVE, now);
        }
    }

    public static void enterStoreMode(HttpSession session, Long storeId) {
        if (!storeMode(session)) {
            if (session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long prior) {
                session.setAttribute(PRIOR_STORE, prior);
            }
            if (session.getAttribute(ComplementInstallations.SESSION_KEY) instanceof Long complements) {
                session.setAttribute(PRIOR_COMPLEMENTS, complements);
                session.removeAttribute(ComplementInstallations.SESSION_KEY);
            }
        }
        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, storeId);
        session.setAttribute(STORE_MODE_SESSION_KEY, true);
        session.setAttribute(STORE_MODE_STORE_ID_SESSION_KEY, storeId);
    }

    public static void clearStoreMode(HttpSession session, boolean restoreMerchant) {
        if (!storeMode(session)) return;
        session.removeAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        if (restoreMerchant && session.getAttribute(PRIOR_STORE) instanceof Long prior) {
            session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, prior);
        }
        if (restoreMerchant && session.getAttribute(PRIOR_COMPLEMENTS) instanceof Long complements) {
            session.setAttribute(ComplementInstallations.SESSION_KEY, complements);
        }
        session.removeAttribute(PRIOR_STORE);
        session.removeAttribute(PRIOR_COMPLEMENTS);
        session.removeAttribute(STORE_MODE_SESSION_KEY);
        session.removeAttribute(STORE_MODE_STORE_ID_SESSION_KEY);
    }

    private static boolean storeMode(HttpSession session) {
        return session != null && (Boolean.TRUE.equals(session.getAttribute(STORE_MODE_SESSION_KEY))
                || session.getAttribute(STORE_MODE_STORE_ID_SESSION_KEY) != null);
    }

    private static boolean validStoreMode(HttpSession session) {
        return Boolean.TRUE.equals(session.getAttribute(STORE_MODE_SESSION_KEY))
                && session.getAttribute(STORE_MODE_STORE_ID_SESSION_KEY) instanceof Long store
                && store.equals(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY));
    }

    private static boolean isBackofficePath(String path) {
        return path.equals("/backoffice") || path.startsWith("/backoffice/");
    }

    private static boolean independentMerchantEntry(String path, String method) {
        return path.equals("/oauth/callback") || path.equals("/admin/embedded") || path.equals("/admin/nexo/session")
                || path.equals("/admin/nexo/open-tab") && "POST".equals(method);
    }

    public static void usePersistedFlagTarget(HttpServletRequest request, String persistedKey, boolean enabled) {
        if (request.getAttribute(AUDIT) instanceof Audit audit) {
            boolean release = java.util.Arrays.stream(GlobalReleaseFlags.Flag.values())
                    .anyMatch(flag -> flag.key().equals(persistedKey));
            String action = release ? audit.action() + (enabled ? " enabled" : " disabled") : audit.action();
            request.setAttribute(AUDIT, new Audit(audit.actor(), action, flagTarget(persistedKey)));
        }
    }

    private static String flagTarget(String input) {
        String key = FeatureFlag.canonicalKey(input);
        return key == null ? null : "flag:" + key;
    }

    private static String auditTarget(HttpServletRequest request, String route, boolean mode, HttpSession session) {
        if (route.equals("/backoffice/flags") && "POST".equals(request.getMethod())) {
            return flagTarget(request.getParameter("key"));
        }
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?, ?> values) {
            for (String field : new String[] {"ticketId", "storeId", "id", "productId", "orderId"}) {
                Object value = values.get(field);
                if (value instanceof String id && id.matches("[0-9]{1,20}")) {
                    return switch (field) {
                        case "ticketId" -> "ticket:" + id;
                        case "storeId" -> "store:" + id;
                        default -> route.length() < 150 ? route + ":" + id : null;
                    };
                }
            }
        }
        return mode ? "store:" + session.getAttribute(STORE_MODE_STORE_ID_SESSION_KEY) : null;
    }

    static boolean sameOrigin(HttpServletRequest request) {
        String source = request.getHeader("Origin");
        if (source == null) source = request.getHeader("Referer");
        if (source == null) return false;
        try {
            URI uri = URI.create(source);
            if (uri.getHost() == null || uri.getUserInfo() != null
                    || !request.getScheme().equalsIgnoreCase(uri.getScheme())) return false;
            int port = uri.getPort() == -1 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort();
            return request.getServerName().equalsIgnoreCase(uri.getHost()) && request.getServerPort() == port;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
