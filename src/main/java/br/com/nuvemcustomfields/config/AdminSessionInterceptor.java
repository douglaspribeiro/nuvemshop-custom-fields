package br.com.nuvemcustomfields.config;

import br.com.nuvemcustomfields.controller.AdminStoreConnectionController;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.complements.ComplementInstallations;
import br.com.nuvemcustomfields.controller.ProductionItemsController;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.StoreConnectionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.HandlerMethod;
import java.time.Instant;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.support.RequestContextUtils;

import java.util.Locale;
import java.util.Optional;

@Component
public class AdminSessionInterceptor implements HandlerInterceptor {

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminSessionInterceptor.class);

    public static final String STORE_SESSION_KEY = "storeId";

    private final StoreRepository storeRepository;
    private final StoreConnectionService connection;

    public AdminSessionInterceptor(StoreRepository storeRepository, StoreConnectionService connection) {
        this.storeRepository = storeRepository;
        this.connection = connection;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (request.getSession(false) != null
                && request.getSession(false).getAttribute(ProductionItemsController.SESSION_MEMBER) != null) {
            response.sendRedirect(request.getContextPath() + "/production");
            return false;
        }
        if (ComplementInstallations.standalone(request.getSession(false))) {
            if (!Boolean.TRUE.equals(request.getSession(false).getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY))) {
                String path = request.getRequestURI().substring(request.getContextPath().length());
                if (path.equals(ComplementInstallations.PANEL_PATH)
                        || path.startsWith(ComplementInstallations.PANEL_PATH + "/")) return true;
                response.sendRedirect(request.getContextPath() + ComplementInstallations.PANEL_PATH);
                return false;
            }
        }
        Object storeId = request.getSession().getAttribute(STORE_SESSION_KEY);
        if (storeId instanceof Long id) {
            Optional<Store> activeStore = storeRepository.findActiveByStoreId(id);
            LOGGER.debug(
                    "admin.session.check uri={} store_id={} active_store_found={}",
                    request.getRequestURI(),
                    id,
                    activeStore.isPresent()
            );
            if (activeStore.isPresent()) {
                Store store = activeStore.get();
                applyStoreLocale(request, store);
                if (isMerchantPage(request, handler)) {
                    recordMerchantAccess(store);
                    String reconnectPath = request.getContextPath() + AdminStoreConnectionController.PATH;
                    if ("GET".equals(request.getMethod()) && !reconnectPath.equals(request.getRequestURI())) {
                        String issue = connection.verifyKnownFailure(store);
                        if (issue != null) {
                            RequestContextUtils.getOutputFlashMap(request).put(AdminStoreConnectionController.ISSUE_ATTRIBUTE, issue);
                            RequestContextUtils.saveOutputFlashMap(reconnectPath, request, response);
                            response.sendRedirect(reconnectPath);
                            return false;
                        }
                    }
                }
                return true;
            }
        } else {
            LOGGER.warn(
                    "admin.session.missing uri={} store_id={}",
                    request.getRequestURI(),
                    storeId
            );
        }
        LOGGER.warn("admin.session.redirect_embedded uri={}", request.getRequestURI());
        response.sendRedirect("/admin/embedded");
        return false;
    }

    private boolean isMerchantPage(HttpServletRequest request, Object handler) {
        return !Boolean.TRUE.equals(request.getSession().getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY))
                && handler instanceof HandlerMethod method && method.getMethod().getReturnType() == String.class
                && !method.hasMethodAnnotation(ResponseBody.class)
                && !AnnotatedElementUtils.hasAnnotation(method.getBeanType(), ResponseBody.class);
    }

    private void recordMerchantAccess(Store store) {
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(60);
        if (store.getLastAdminAccessAt() != null && store.getLastAdminAccessAt().isAfter(cutoff)) return;
        // One write at most per minute per store, guarded in SQL for concurrent requests.
        if (storeRepository.recordAdminAccess(store.getStoreId(), now, cutoff) > 0) store.setLastAdminAccessAt(now);
    }

    /** So escreve na sessao quando muda: evita replicar sessao a cada request. */
    private void applyStoreLocale(HttpServletRequest request, Store store) {
        Locale locale = StoreLocale.forCountry(store.getStoreCountryCode());
        if (!locale.equals(request.getSession().getAttribute(AppLocaleResolver.SESSION_KEY))) {
            request.getSession().setAttribute(AppLocaleResolver.SESSION_KEY, locale);
            LOGGER.debug(
                    "admin.session.locale.applied store_id={} country={} locale={} uri={}",
                    store.getStoreId(),
                    store.getStoreCountryCode(),
                    locale.toLanguageTag(),
                    request.getRequestURI()
            );
        }
    }
}
