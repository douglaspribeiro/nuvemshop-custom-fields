package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.service.LivePreviewAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class LivePreviewMenuModelAdvice {

    private final LivePreviewAccess access;

    public LivePreviewMenuModelAdvice(LivePreviewAccess access) {
        this.access = access;
    }

    @ModelAttribute("livePreviewVisible")
    public boolean livePreviewVisible(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null && session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id
                && access.allows(id);
    }
}
