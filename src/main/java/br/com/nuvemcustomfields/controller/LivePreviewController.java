package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.LivePreviewService;
import br.com.nuvemcustomfields.service.OrderProductionService;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/products/{productId}/live-preview")
public class LivePreviewController {
    private final AdminStoreService stores;
    private final LivePreviewService preview;

    public LivePreviewController(AdminStoreService stores, LivePreviewService preview) {
        this.stores = stores;
        this.preview = preview;
    }

    @GetMapping
    public String edit(@PathVariable Long productId, HttpSession session, Model model) {
        Store store = stores.requireCurrentStore(session);
        var rule = preview.requireRule(store, productId);
        model.addAttribute("store", store);
        model.addAttribute("rule", rule);
        if (!model.containsAttribute("composition")) {
            model.addAttribute("composition", preview.editorComposition(rule));
        }
        model.addAttribute("maxFaces", LivePreviewComposition.MAX_FACES);
        model.addAttribute("maxAreas", LivePreviewComposition.MAX_AREAS);
        model.addAttribute("maxCompositionBytes", LivePreviewComposition.MAX_JSON_BYTES);
        model.addAttribute("textFields", rule.getFields().stream().filter(LivePreview::acceptsField).toList());
        if (OrderProductionService.allowed(store)) {
            model.addAttribute("optionFields", rule.getFields().stream().filter(LivePreviewService::acceptsOptionField).toList());
            model.addAttribute("photoFields", rule.getFields().stream().filter(LivePreviewService::acceptsPhotoField).toList());
        }
        String token = (String) session.getAttribute(sessionKey(store));
        if (token == null) {
            token = UUID.randomUUID().toString();
            session.setAttribute(sessionKey(store), token);
        }
        model.addAttribute("previewToken", token);
        try {
            var catalog = preview.catalog(store, productId);
            model.addAttribute("catalogImages", catalog.images());
            model.addAttribute("catalogVariants", preview.eligibleVariants(rule, catalog));
        } catch (RestClientException | IllegalArgumentException unavailable) {
            model.addAttribute("catalogUnavailable", true);
            model.addAttribute("catalogImages", List.of());
        }
        return "admin/live-preview";
    }

    @PostMapping(params = "composition")
    public String saveComposition(@PathVariable Long productId, @RequestParam String token,
                                  @RequestParam String composition, HttpSession session, RedirectAttributes flash) {
        Store store = authorized(session, token);
        preview.requireRule(store, productId);
        LivePreviewComposition draft = null;
        try {
            draft = LivePreviewComposition.fromJson(composition);
            preview.saveComposition(store, productId, draft, preview.catalog(store, productId));
            flash.addFlashAttribute("previewSaved", true);
        } catch (RestClientException unavailable) {
            flash.addFlashAttribute("previewError", "live.preview.catalog.error");
        } catch (LivePreviewComposition.SizeExceeded tooLarge) {
            flash.addFlashAttribute("previewError", "live.preview.composition.too.large");
        } catch (IllegalArgumentException invalid) {
            flash.addFlashAttribute("previewError", "live.preview.composition.invalid");
        }
        if (draft != null && flash.getFlashAttributes().containsKey("previewError")) {
            flash.addFlashAttribute("composition", draft.toJson());
        }
        return redirect(productId);
    }

    @PostMapping(params = {"imageId", "!composition"})
    public String save(@PathVariable Long productId, @RequestParam String token, @RequestParam Long imageId,
                       @RequestParam Long fieldId, @RequestParam Integer left, @RequestParam Integer top,
                       @RequestParam Integer width, @RequestParam Integer height,
                       HttpSession session, RedirectAttributes flash) {
        Store store = authorized(session, token);
        preview.requireRule(store, productId);
        try {
            var image = preview.catalog(store, productId).images().stream().filter(item -> imageId == item.id())
                    .findFirst().orElseThrow(IllegalArgumentException::new);
            preview.save(store, productId, new LivePreview(imageId, image.url(), fieldId, left, top, width, height));
            flash.addFlashAttribute("previewSaved", true);
        } catch (RestClientException unavailable) {
            flash.addFlashAttribute("previewError", "live.preview.catalog.error");
        } catch (IllegalArgumentException invalid) {
            flash.addFlashAttribute("previewError", "live.preview.invalid");
        }
        return redirect(productId);
    }

    @PostMapping("/remove")
    public String remove(@PathVariable Long productId, @RequestParam String token,
                         HttpSession session, RedirectAttributes flash) {
        preview.save(authorized(session, token), productId, null);
        flash.addFlashAttribute("previewRemoved", true);
        return redirect(productId);
    }

    private Store authorized(HttpSession session, String token) {
        Store store = stores.requireCurrentStore(session);
        if (!preview.available(store)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (!token.equals(session.getAttribute(sessionKey(store)))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return store;
    }

    private static String sessionKey(Store store) {
        return "livePreviewToken:" + store.getStoreId();
    }

    private static String redirect(Long productId) {
        return "redirect:/admin/products/" + productId + "/live-preview";
    }
}
