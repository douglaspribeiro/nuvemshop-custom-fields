package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.conversion.InformationContent.Kind;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping(ConversionInformationEditor.PATH)
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class ConversionInformationEditor {
    static final String PATH = ConversionEditor.PATH + "/information";
    private static final String VIEW = "conversion/information";
    private final ConversionInformation information;

    ConversionInformationEditor(ConversionInformation information) {
        this.information = information;
    }

    @ModelAttribute
    public void disableCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public String edit(@RequestParam(required = false) Long product, HttpServletRequest request, Model model) {
        var session = ConversionSession.require(request);
        var catalog = ConversionFixture.forStore(session.storeId()).products;
        long productId = product == null ? catalog.getFirst().id() : product;
        return page(session, productId, request, model);
    }

    @PostMapping("/{productId}/{kind}/save")
    public String save(@PathVariable long productId, @PathVariable Kind kind, @RequestParam long revision,
                       @RequestParam(required = false) String title, @RequestParam(required = false) String body,
                       @RequestParam(required = false) String url, @RequestParam(required = false) String benefit,
                       @RequestParam(required = false) String csrf,
                       HttpServletRequest request, HttpServletResponse response, Model model, RedirectAttributes flash) {
        var session = ConversionSession.require(request);
        session.requireCsrf(csrf);
        var submitted = new InformationContent(title, body, url, benefit);
        try {
            information.save(session, productId, kind, revision, submitted);
            flash.addFlashAttribute("notice", "conversion.notice.saved");
            return redirect(productId, kind);
        } catch (CampaignCopy.Invalid invalid) {
            response.setStatus("conversion.error.stale".equals(invalid.getMessage()) ? 409 : 422);
            model.addAttribute("error", invalid.getMessage());
            model.addAttribute("errorKind", kind);
            // A stale form must be reloaded before editing the new revision.
            if (response.getStatus() == 422) model.addAttribute("submitted", submitted);
            return page(session, productId, request, model);
        }
    }

    @PostMapping("/{productId}/{kind}/{action:publish|pause}")
    public String change(@PathVariable long productId, @PathVariable Kind kind, @PathVariable String action,
                         @RequestParam long revision, @RequestParam(required = false) String csrf,
                         HttpServletRequest request, RedirectAttributes flash) {
        var session = ConversionSession.require(request);
        session.requireCsrf(csrf);
        boolean publish = "publish".equals(action);
        try {
            information.change(session, productId, kind, revision, publish);
            flash.addFlashAttribute("notice", publish ? "conversion.info.published" : "conversion.info.paused");
        } catch (CampaignCopy.Invalid invalid) {
            flash.addFlashAttribute("error", invalid.getMessage());
        }
        return redirect(productId, kind);
    }

    @ExceptionHandler(DataAccessException.class)
    public String unavailable(HttpServletResponse response, Model model) {
        response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        model.addAttribute("error", "conversion.error.unavailable");
        return "conversion/unavailable";
    }

    private String page(ConversionSession session, long productId, HttpServletRequest request, Model model) {
        var data = information.page(session, productId);
        ConversionEditor.page(data.owner(), session, request, model);
        model.addAttribute("catalog", ConversionFixture.forStore(session.storeId()).products);
        model.addAttribute("productId", productId);
        model.addAttribute("components", data.components());
        model.addAttribute("buyerComponents", data.access()
                ? data.components().stream().filter(ConversionInformation.Component::visible).toList() : List.of());
        model.addAttribute("access", data.access());
        return VIEW;
    }

    private static String redirect(long productId, Kind kind) {
        return "redirect:" + PATH + "?product=" + productId + "#info-" + kind.key();
    }
}
