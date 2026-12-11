package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

/** Entry point for Nuvemshop admin links. Query parameters never authenticate a store. */
@Controller
public class OrderFilesLinkController {
    private static final String PENDING="orderFilesNavigation";
    private final StoreRepository stores;
    public OrderFilesLinkController(StoreRepository stores){this.stores=stores;}
    private interface AdminDestination extends Serializable {
        long storeId();
        Instant expiresAt();
        String path();
    }

    private record Destination(long storeId, long orderId, Instant expiresAt) implements AdminDestination {
        public String path() { return "/admin/buyer-uploads?orderId=" + orderId; }
    }

    private record PageDestination(long storeId, String path, Instant expiresAt) implements AdminDestination {}

    @GetMapping("/nuvemshop/order-files")
    public String open(@RequestParam long store,@RequestParam long id,HttpSession session) {
        if(store<=0 || id<=0)throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return navigate(new Destination(store, id, Instant.now().plusSeconds(600)), session);
    }

    @GetMapping("/nuvemshop/product-fields")
    public String openProduct(@RequestParam long store, @RequestParam long id, HttpSession session) {
        return openPage(store, List.of(id), "/admin/products/" + id + "/fields", session);
    }

    @GetMapping("/nuvemshop/order-answers")
    public String openOrderAnswers(@RequestParam long store, @RequestParam long id, HttpSession session) {
        return openPage(store, List.of(id), "/admin/dashboard?orderId=" + id, session);
    }

    @GetMapping("/nuvemshop/orders-export")
    public String exportOrders(@RequestParam long store, @RequestParam List<Long> id, HttpSession session) {
        var destination = UriComponentsBuilder.fromPath("/admin/dashboard/export.csv")
                .queryParam("orderId", id.stream().distinct().toList()).toUriString();
        return openPage(store, id, destination, session);
    }

    @GetMapping("/nuvemshop/product-template")
    public String openProductTemplate(@RequestParam long store, @RequestParam long id, HttpSession session) {
        return openPage(store, List.of(id), "/admin/templates?productId=" + id, session);
    }

    private String openPage(long store, List<Long> ids, String path, HttpSession session) {
        if (store <= 0 || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return navigate(new PageDestination(store, path, Instant.now().plusSeconds(600)), session);
    }

    private String navigate(AdminDestination destination, HttpSession session) {
        Object owner=session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        if(owner instanceof Long active && stores.findActiveByStoreId(active).isPresent()) {
            session.removeAttribute(PENDING);
            if(active!=destination.storeId())throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            return "redirect:"+destination.path();
        }
        session.setAttribute(PENDING,destination);
        return "redirect:/admin/embedded";
    }
    static String afterAuthentication(HttpSession session,long storeId) {
        Object pending=session.getAttribute(PENDING);session.removeAttribute(PENDING);
        if(pending instanceof AdminDestination destination && destination.storeId()==storeId && destination.expiresAt().isAfter(Instant.now()))
            return destination.path();
        return "/admin";
    }
}
