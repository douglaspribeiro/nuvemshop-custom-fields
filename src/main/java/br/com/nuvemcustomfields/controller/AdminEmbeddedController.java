package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.NexoSessionTokenService;
import br.com.nuvemcustomfields.restock.RestockAccess;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.Map;

@Controller
public class AdminEmbeddedController {

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminEmbeddedController.class);

    private final NuvemshopProperties properties;
    private final StoreRepository storeRepository;
    private final NexoSessionTokenService nexoSessionTokenService;

    public AdminEmbeddedController(
            NuvemshopProperties properties,
            StoreRepository storeRepository,
            NexoSessionTokenService nexoSessionTokenService
    ) {
        this.properties = properties;
        this.storeRepository = storeRepository;
        this.nexoSessionTokenService = nexoSessionTokenService;
    }

    @GetMapping("/admin/embedded")
    public String embedded(HttpSession session, Model model,
                           @RequestHeader(value = "Sec-Fetch-Dest", required = false) String destination) {
        Object storeId = session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        if (!"iframe".equals(destination) && storeId instanceof Long id
                && storeRepository.findActiveByStoreId(id).isPresent()) {
            LOGGER.debug("admin.embedded.session_present store_id={}", id);
            return "redirect:"+OrderFilesLinkController.afterAuthentication(session,id);
        }
        LOGGER.debug("admin.embedded.open");
        model.addAttribute("nuvemshopClientId", properties.clientId());
        return "admin/embedded";
    }

    @PostMapping(
            value = "/admin/nexo/session",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    @ResponseBody
    public ResponseEntity<Map<String, Object>> createSession(@RequestBody NexoSessionRequest request, HttpSession session) {
        try {
            Long storeId = nexoSessionTokenService.requireStoreId(request.token());
            return storeRepository.findActiveByStoreId(storeId)
                    .map(store -> {
                        session.removeAttribute(RestockAccess.SESSION);
                        BackofficeSessionInterceptor.clearStoreMode(session, false);
                        session.setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, store.getStoreId());
                        LOGGER.info("admin.nexo.session.created store_id={}", store.getStoreId());
                        return ResponseEntity.ok(Map.<String, Object>of("redirect", OrderFilesLinkController.afterAuthentication(session,store.getStoreId())));
                    })
                    .orElseGet(() -> {
                        LOGGER.warn("admin.nexo.session.store_not_found store_id={}", storeId);
                        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                                .body(Map.<String, Object>of("error", "Loja ativa nao encontrada."));
                    });
        } catch (IllegalArgumentException ex) {
            LOGGER.warn("admin.nexo.session.invalid_token message={}", ex.getMessage());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.<String, Object>of("error", ex.getMessage()));
        }
    }

    @PostMapping(value = "/admin/nexo/open-tab", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public String openTab(@RequestParam String token, @RequestHeader(value = "Origin", required = false) String origin,
                          HttpServletRequest request) {
        URI appUrl = URI.create(properties.appBaseUrl());
        String ownOrigin = appUrl.getScheme() + "://" + appUrl.getAuthority();
        if (!ownOrigin.equals(origin)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);

        Long storeId;
        try {
            storeId = nexoSessionTokenService.requireStoreId(token);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (storeRepository.findActiveByStoreId(storeId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var session = request.getSession(false);
        if (session != null && (!storeId.equals(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY))
                || Boolean.TRUE.equals(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY)))) {
            session.invalidate();
        }
        request.getSession().setAttribute(AdminSessionInterceptor.STORE_SESSION_KEY, storeId);
        return "redirect:/admin";
    }

    public record NexoSessionRequest(String token) {
    }
}
