package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.BuyerUploadLedger;
import br.com.nuvemcustomfields.service.BuyerUploadPolicy;
import br.com.nuvemcustomfields.service.BuyerUploadService;
import br.com.nuvemcustomfields.service.LivePreviewArtwork;
import br.com.nuvemcustomfields.service.OrderProductionService;
import br.com.nuvemcustomfields.service.ProductionAccessService;
import br.com.nuvemcustomfields.service.ProductionItemExportService;
import br.com.nuvemcustomfields.service.ProductionItemExportService.Format;
import br.com.nuvemcustomfields.service.ProductionItemService;
import br.com.nuvemcustomfields.service.ProductionItemService.Filter;
import br.com.nuvemcustomfields.service.ProductionItemService.Key;
import br.com.nuvemcustomfields.service.ProductionItemService.Priority;
import br.com.nuvemcustomfields.service.ProductionItemService.State;
import br.com.nuvemcustomfields.service.ProductionMediaService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class ProductionItemsController {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    public static final String SESSION_MEMBER = "productionMember";
    private static final String SESSION_EXPIRY = "productionSessionExpiry";
    private static final String CSRF = "productionCsrf";

    private final ProductionAccessService access;
    private final StoreRepository stores;
    private final boolean operatorAccessEnabled;
    private final ProductionItemService items;
    private final BuyerUploadService uploads;
    private final ProductionMediaService media;
    private final ProductionItemExportService exports;
    private final LivePreviewArtwork artwork;
    private final Messages messages;

    public ProductionItemsController(ProductionAccessService access, ProductionItemService items,
                                     BuyerUploadService uploads, ProductionMediaService media, Messages messages,
                                     ProductionItemExportService exports, LivePreviewArtwork artwork, StoreRepository stores,
                                     @Value("${production.operator-access-enabled:false}") boolean operatorAccessEnabled) {
        this.access = access;
        this.stores = stores;
        this.operatorAccessEnabled = operatorAccessEnabled;
        this.items = items;
        this.uploads = uploads;
        this.media = media;
        this.exports = exports;
        this.artwork = artwork;
        this.messages = messages;
    }

    @ModelAttribute
    void noCache(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Content-Type-Options", "nosniff");
    }

    @GetMapping("/production/login")
    String login(HttpSession session, Model model) {
        if (session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long) return "redirect:/production";
        if (!operatorAccessEnabled) return "redirect:/admin/embedded";
        model.addAttribute("csrf", token(session));
        return "production/login";
    }

    @PostMapping("/production/login")
    String login(@RequestParam String credential, @RequestParam String csrf, HttpServletRequest request) {
        requireOperatorAccess();
        verify(request.getSession(false), csrf);
        var authorization = access.login(credential);
        open(request, authorization.member().id(), authorization.store().getStoreCountryCode());
        return "redirect:/production";
    }

    @PostMapping("/production/activate")
    String activate(@RequestParam String invitation, @RequestParam String csrf, HttpServletRequest request, Model model) {
        requireOperatorAccess();
        releaseFlags.requireProduction();
        verify(request.getSession(false), csrf);
        var activation = access.activate(invitation);
        var authorization = access.require(activation.member().id());
        open(request, activation.member().id(), authorization.store().getStoreCountryCode());
        model.addAttribute("secret", activation.credential());
        model.addAttribute("activation", true);
        return "production/code";
    }

    @PostMapping("/production/logout")
    String logout(@RequestParam String csrf, HttpServletRequest request) {
        requireOperatorAccess();
        var session = request.getSession(false);
        verify(session, csrf);
        if (session.getAttribute(SESSION_MEMBER) != null) session.invalidate();
        return "redirect:/production/login";
    }

    @GetMapping("/production")
    String queue(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                 @RequestParam(defaultValue = "") String order, @RequestParam(defaultValue = "") String product,
                 @RequestParam(defaultValue = "") String variant, @RequestParam(required = false) State state,
                 HttpServletRequest request, Model model) {
        var authorization = view(request, model);
        var window = OrderProductionService.parseWindow(from, to);
        model.addAttribute("window", window);
        var filter = new Filter(order, product, variant, state);
        model.addAttribute("filter", filter);
        model.addAttribute("items", items.list(authorization.store(), window, filter));
        model.addAttribute("fileCounts", items.fileCounts(authorization.store(), window));
        return "production/queue";
    }

    @PostMapping("/production/refresh")
    String refresh(@RequestParam String from, @RequestParam String to,
                   @RequestParam(defaultValue = "") String order, @RequestParam(defaultValue = "") String product,
                   @RequestParam(defaultValue = "") String variant, @RequestParam(required = false) State state,
                   @RequestParam String csrf, HttpServletRequest request, RedirectAttributes redirect) {
        var authorization = change(request, csrf);
        releaseFlags.requireProduction();
        var window = OrderProductionService.parseWindow(from, to);
        items.refresh(authorization.store(), window);
        redirect.addAttribute("from", from);
        redirect.addAttribute("to", to);
        redirect.addAttribute("order", order);
        redirect.addAttribute("product", product);
        redirect.addAttribute("variant", variant);
        if (state != null) redirect.addAttribute("state", state);
        redirect.addFlashAttribute("saved", true);
        return "redirect:/production";
    }

    @GetMapping("/production/orders/{orderId}/items/{itemId}")
    String detail(@PathVariable long orderId, @PathVariable long itemId, HttpServletRequest request, Model model) {
        var authorization = view(request, model);
        var key = new Key(orderId, itemId);
        var item = items.get(authorization.store(), key);
        model.addAttribute("item", item);
        model.addAttribute("history", items.history(authorization.store(), key));
        model.addAttribute("files", items.files(authorization.store(), item));
        model.addAttribute("artwork", artwork.faces(authorization.store().getStoreId(), key));
        model.addAttribute("imagesAvailable", Instant.now().isBefore(item.createdAt().plus(BuyerUploadPolicy.ORDER_RETENTION)));
        return "production/item";
    }

    @GetMapping("/production/orders/{orderId}/items/{itemId}/artwork/{face}/{layer}")
    ResponseEntity<StreamingResponseBody> artwork(@PathVariable long orderId, @PathVariable long itemId,
            @PathVariable int face, @PathVariable String layer, @RequestParam(defaultValue = "false") boolean download,
            HttpServletRequest request) {
        var authorization = require(request);
        var key = new Key(orderId, itemId);
        var store = authorization.store();
        items.get(store, key);
        if (face < 1 || face > LivePreviewComposition.MAX_FACES
                || !(layer.equals("presentation") || layer.equals("overlay"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var body = artwork.image(store.getStoreId(), key, face, layer.equals("overlay"));
        if (body == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var disposition = download ? ContentDisposition.attachment() : ContentDisposition.inline();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename("face-" + face + "-" + layer + ".png").build().toString())
                .contentType(MediaType.IMAGE_PNG).contentLength(body.length)
                .body(output -> {
                    recheck(request, authorization);
                    output.write(body);
                });
    }

    @PostMapping("/production/orders/{orderId}/items/{itemId}")
    String update(@PathVariable long orderId, @PathVariable long itemId, @RequestParam long revision,
                  @RequestParam State state, @RequestParam Priority priority, @RequestParam(required = false) LocalDate dueDate,
                  @RequestParam String notes, @RequestParam(defaultValue = "false") boolean acknowledge,
                  @RequestParam String csrf, HttpServletRequest request, RedirectAttributes redirect) {
        var authorization = change(request, csrf);
        releaseFlags.requireProduction();
        items.update(authorization.store(), Map.of(new Key(orderId, itemId), revision), state, priority,
                dueDate, notes, true, acknowledge, authorization.actor());
        redirect.addFlashAttribute("saved", true);
        return "redirect:/production/orders/" + orderId + "/items/" + itemId;
    }

    @PostMapping("/production/bulk")
    String bulk(@RequestParam(required = false, name = "selected") List<String> selection, @RequestParam State state,
                @RequestParam String from, @RequestParam String to,
                @RequestParam(defaultValue = "") String order, @RequestParam(defaultValue = "") String product,
                @RequestParam(defaultValue = "") String variant, @RequestParam(required = false) State filterState,
                @RequestParam String csrf, HttpServletRequest request, RedirectAttributes redirect) {
        var authorization = change(request, csrf);
        releaseFlags.requireProduction();
        items.update(authorization.store(), selected(selection), state, null, null, null,
                false, false, authorization.actor());
        redirect.addAttribute("from", from);
        redirect.addAttribute("to", to);
        redirect.addAttribute("order", order);
        redirect.addAttribute("product", product);
        redirect.addAttribute("variant", variant);
        if (filterState != null) redirect.addAttribute("state", filterState);
        redirect.addFlashAttribute("saved", true);
        return "redirect:/production";
    }

    @PostMapping("/production/export/preview")
    String exportPreview(@RequestParam String from, @RequestParam String to,
                         @RequestParam(defaultValue = "") String order, @RequestParam(defaultValue = "") String product,
                         @RequestParam(defaultValue = "") String variant, @RequestParam(required = false) State filterState,
                         @RequestParam(name = "selected", required = false) List<String> requested,
                         @RequestParam(defaultValue = "false") boolean filtered, @RequestParam String csrf,
                         HttpServletRequest request, Model model) {
        verify(request.getSession(false), csrf);
        var authorization = view(request, model);
        var window = OrderProductionService.parseWindow(from, to);
        var filter = new Filter(order, product, variant, filterState);
        var selection = exports.select(authorization.store(), window, filter, filtered ? null : selected(requested));
        model.addAttribute("window", window);
        model.addAttribute("filter", filter);
        model.addAttribute("items", selection.items());
        model.addAttribute("filtered", filtered);
        model.addAttribute("labelReview", selection.items().stream()
                .anyMatch(item -> item.review() != ProductionItemService.Review.NONE));
        model.addAttribute("quantity", selection.items().stream().mapToLong(item -> item.productionSnapshot().quantity()).sum());
        model.addAttribute("maxItems", ProductionItemExportService.MAX_ITEMS);
        return "production/export";
    }

    @PostMapping("/production/export/download")
    ResponseEntity<byte[]> export(@RequestParam String from, @RequestParam String to,
                                  @RequestParam(defaultValue = "") String order, @RequestParam(defaultValue = "") String product,
                                  @RequestParam(defaultValue = "") String variant, @RequestParam(required = false) State filterState,
                                  @RequestParam(name = "selected") List<String> requested, @RequestParam Format format,
                                  @RequestParam String csrf, HttpServletRequest request) {
        var authorization = change(request, csrf);
        var window = OrderProductionService.parseWindow(from, to);
        var filter = new Filter(order, product, variant, filterState);
        var selection = exports.select(authorization.store(), window, filter, selected(requested));
        byte[] body;
        try {
            body = exports.write(authorization.store(), selection, format);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "production.export.failed", ex);
        }
        recheck(request, authorization);
        var disposition = format.inline() ? ContentDisposition.inline() : ContentDisposition.attachment();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(format.fileName()).build().toString())
                .contentType(format.contentType()).contentLength(body.length).body(body);
    }

    @GetMapping("/production/orders/{orderId}/items/{itemId}/files/{id}")
    ResponseEntity<StreamingResponseBody> file(@PathVariable long orderId, @PathVariable long itemId,
                                               @PathVariable String id, HttpServletRequest request) {
        var authorization = require(request);
        var store = authorization.store();
        var item = items.get(store, new Key(orderId, itemId));
        if (items.files(store, item).stream().noneMatch(file -> file.id().equals(id))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String composition = items.compositionFile(store, item, id);
        if (composition != null) {
            byte[] body = composition.getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("composicao.json").build().toString())
                    .contentType(MediaType.APPLICATION_JSON).contentLength(body.length)
                    .body(output -> {
                        recheck(request, authorization);
                        output.write(body);
                    });
        }
        BuyerUploadService.ArchiveFile file;
        try {
            file = uploads.archive(store.getStoreId(), List.of(id)).files().getFirst();
        } catch (BuyerUploadLedger.Rejected ex) {
            throw new ResponseStatusException("upload.rate.limit".equals(ex.getMessage())
                    ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.NOT_FOUND);
        }
        if (file.orderId() != orderId || file.itemId() != itemId) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.name(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(file.size())
                .body(output -> {
                    recheck(request, authorization);
                    try (var input = uploads.openArchiveFile(file)) { input.transferTo(output); }
                });
    }

    @GetMapping("/production/orders/{orderId}/items/{itemId}/images/{id}")
    ResponseEntity<StreamingResponseBody> image(@PathVariable long orderId, @PathVariable long itemId,
                                                @PathVariable String id, HttpServletRequest request) {
        var authorization = require(request);
        var item = items.get(authorization.store(), new Key(orderId, itemId));
        if (!Instant.now().isBefore(item.createdAt().plus(BuyerUploadPolicy.ORDER_RETENTION))
                || !(hasImage(item.snapshot(), id) || hasImage(item.current(), id))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_JPEG)
                .body(output -> {
                    recheck(request, authorization);
                    try (var input = media.open(authorization.store().getStoreId(), id)) { input.transferTo(output); }
                });
    }

    private static boolean hasImage(ProductionItemService.Snapshot snapshot, String id) {
        return snapshot != null && snapshot.images().stream().anyMatch(choice -> id.equals(choice.imageId()));
    }

    @GetMapping("/production/team")
    String team(HttpServletRequest request, Model model) {
        var authorization = view(request, model);
        model.addAttribute("members", access.roster(authorization.operatorId()));
        return "production/team";
    }

    @PostMapping("/production/team/invite")
    String invite(@RequestParam String name, @RequestParam String csrf, HttpServletRequest request, Model model) {
        var manager = change(request, csrf);
        releaseFlags.requireProduction();
        model.addAttribute("secret", access.inviteOperator(manager.operatorId(), name));
        return "production/code";
    }

    @PostMapping("/production/team/{id}/revoke")
    String revoke(@PathVariable String id, @RequestParam String csrf, HttpServletRequest request,
                  RedirectAttributes redirect) {
        var manager = change(request, csrf);
        access.revokeOperator(manager.operatorId(), id);
        redirect.addFlashAttribute("saved", true);
        return "redirect:/production/team";
    }

    @ExceptionHandler(ResponseStatusException.class)
    String failure(ResponseStatusException ex, HttpServletResponse response, Model model, HttpServletRequest request) {
        response.setStatus(ex.getStatusCode().value());
        String reason = ex.getReason();
        model.addAttribute("error", messages.get(reason != null && (reason.startsWith("production.")
                || reason.startsWith("admin.dashboard.")) ? reason : "production.item.failed"));
        var session = request.getSession(false);
        boolean merchant = session != null && session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long;
        model.addAttribute("merchant", merchant);
        model.addAttribute("signIn", !merchant && (session == null || session.getAttribute(SESSION_MEMBER) == null));
        return "production/error";
    }

    private Authorization view(HttpServletRequest request, Model model) {
        var authorization = require(request);
        model.addAttribute("member", authorization.member());
        model.addAttribute("productionWritesEnabled", releaseFlags.enabled(
                GlobalReleaseFlags.Flag.ULTRA_PRODUCTION));
        model.addAttribute("csrf", token(request.getSession(false)));
        model.addAttribute("states", State.values());
        model.addAttribute("priorities", Priority.values());
        return authorization;
    }

    private Authorization change(HttpServletRequest request, String csrf) {
        verify(request.getSession(false), csrf);
        return require(request);
    }

    private Authorization require(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || Boolean.TRUE.equals(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY))) {
            throw denied();
        }
        if (session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long storeId) {
            var store = stores.findActiveByStoreId(storeId).orElseThrow(ProductionItemsController::denied);
            OrderProductionService.requireUltra(store);
            return new Authorization(store, null);
        }
        if (!operatorAccessEnabled || !(session.getAttribute(SESSION_MEMBER) instanceof String id)) throw denied();
        try {
            if (!(session.getAttribute(SESSION_EXPIRY) instanceof Instant expiry) || !Instant.now().isBefore(expiry)) {
                throw denied();
            }
            var authorization = access.require(id);
            return new Authorization(authorization.store(), authorization.member());
        } catch (ResponseStatusException ex) {
            session.invalidate();
            throw ex;
        }
    }

    private void requireOperatorAccess() {
        if (!operatorAccessEnabled) throw denied();
    }

    private void recheck(HttpServletRequest request, Authorization original) {
        var current = require(request);
        if (!Objects.equals(original.store().getStoreId(), current.store().getStoreId())
                || !Objects.equals(original.member(), current.member())) {
            throw denied();
        }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "production.access.denied");
    }

    private record Authorization(Store store, ProductionAccessService.Member member) {
        String operatorId() {
            if (member == null) throw denied();
            return member.id();
        }

        String actor() {
            return member == null ? "merchant:" + store.getStoreId() : member.actor();
        }
    }

    private static void open(HttpServletRequest request, String memberId, String country) {
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        var session = request.getSession();
        session.setAttribute(SESSION_MEMBER, memberId);
        session.setAttribute(SESSION_EXPIRY, Instant.now().plus(8, ChronoUnit.HOURS));
        session.setAttribute(AppLocaleResolver.SESSION_KEY, StoreLocale.forCountry(country));
    }

    private static String token(HttpSession session) {
        if (session.getAttribute(CSRF) instanceof String csrf) return csrf;
        String csrf = UUID.randomUUID().toString();
        session.setAttribute(CSRF, csrf);
        return csrf;
    }

    private static void verify(HttpSession session, String value) {
        if (session == null || !(session.getAttribute(CSRF) instanceof String expected) || value == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), value.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "production.access.denied");
        }
    }

    private static Map<Key, Long> selected(List<String> selection) {
        Map<Key, Long> result = new LinkedHashMap<>();
        if (selection == null || selection.isEmpty() || selection.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.item.invalid");
        }
        for (String entry : selection) {
            String[] parts = Objects.toString(entry, "").split(":", -1);
            try {
                if (parts.length != 3) throw new NumberFormatException();
                long order = Long.parseLong(parts[0]);
                long item = Long.parseLong(parts[1]);
                long revision = Long.parseLong(parts[2]);
                if (order <= 0 || item <= 0 || revision < 0 || result.putIfAbsent(new Key(order, item), revision) != null) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.item.invalid");
            }
        }
        return result;
    }
}
