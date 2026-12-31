package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.temporal.ChronoUnit;
import br.com.nuvemcustomfields.dto.ProductSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.server.ResponseStatusException;

@Controller
@RequestMapping(ConversionEditor.PATH)
class ConversionEditor {
    static final String PATH = "/conversion/campaigns";
    private static final String HOME = "redirect:" + PATH;
    private static final String EDITOR = "conversion/editor";
    private static final String BACKGROUND = "#f9efe3";
    private static final String FOREGROUND = "#372219";

    private final ConversionCampaigns campaigns;
    private final ConversionCatalog catalog;
    private final ConversionAccess access;

    ConversionEditor(ConversionCampaigns campaigns, ConversionCatalog catalog, ConversionAccess access) {
        this.campaigns = campaigns;
        this.catalog = catalog;
        this.access = access;
    }

    @ModelAttribute
    public void disableCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public String list(HttpServletRequest request, Model model) {
        var grant = ConversionSession.require(request);
        var data = campaigns.list(grant);
        var locale = page(data.owner(), grant, request, model);
        var formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
                .withLocale(locale).withZone(data.owner().zone());
        model.addAttribute("entries", data.entries().stream()
                .map(entry -> new Row(entry, entry.publishedAt() == null ? null : formatter.format(entry.publishedAt())))
                .toList());
        return "conversion/list";
    }

    @GetMapping("/{id}/results")
    public String results(@PathVariable long id, @RequestParam(required = false) String from,
                          @RequestParam(required = false) String through, HttpServletRequest request,
                          HttpServletResponse response, Model model) {
        var grant = ConversionSession.require(request);
        var panel = campaigns.editPage(grant, id);
        var zone = panel.owner().zone();
        page(panel.owner(), grant, request, model);
        model.addAttribute("campaign", panel.entries().getFirst());
        var today = LocalDate.now(zone);
        var start = parseDate(from, today.minusDays(29));
        var end = parseDate(through, today);
        model.addAttribute("from", start);
        model.addAttribute("through", end);
        if (start == null || end == null || start.isAfter(end) || end.isAfter(today)
                || ChronoUnit.DAYS.between(start, end) >= 366 || start.getYear() < 2000) {
            response.setStatus(422);
            model.addAttribute("error", "conversion.results.invalidPeriod");
        } else {
            model.addAttribute("counts", campaigns.results(grant, id, start.atStartOfDay(zone).toInstant(),
                    end.plusDays(1).atStartOfDay(zone).toInstant()));
        }
        return "conversion/results";
    }

    @GetMapping("/pilot-plan")
    public String pilotPlan(HttpServletRequest request, Model model) {
        var grant = ConversionSession.require(request);
        var panel = campaigns.editPage(grant, null);
        var locale = page(panel.owner(), grant, request, model);
        var plan = campaigns.pilotPlan(grant);
        var format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(locale);
        model.addAttribute("phase", plan.phase().name());
        model.addAttribute("periodEnd", plan.periodEnd() == null ? null :
                format.format(ZonedDateTime.ofInstant(plan.periodEnd(), panel.owner().zone())));
        model.addAttribute("monthlyReference", NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"))
                .format(access.properties().pilot().monthlyReference()));
        return "conversion/pilot-plan";
    }

    @PostMapping("/pilot-plan")
    public String changePilotPlan(@RequestParam ConversionInstallation.PilotAction action,
                                  @RequestParam(required = false) String csrf, HttpServletRequest request,
                                  RedirectAttributes flash) {
        var grant = ConversionSession.require(request);
        grant.requireCsrf(csrf);
        try {
            campaigns.pilotAction(grant, action);
            flash.addFlashAttribute("notice", "conversion.pilot.updated");
        } catch (CampaignCopy.Invalid refused) {
            flash.addFlashAttribute("error", refused.getMessage());
        }
        return HOME + "/pilot-plan";
    }

    private static LocalDate parseDate(String date, LocalDate fallback) {
        if (date == null) return fallback;
        try {
            return LocalDate.parse(date);
        } catch (java.time.format.DateTimeParseException error) {
            return null;
        }
    }

    @GetMapping({"/new", "/{id}/edit"})
    public String edit(@PathVariable(required = false) Long id,
                       @RequestParam(required = false) String q,
                       @RequestParam(required = false, defaultValue = "1") int page,
                       HttpServletRequest request, Model model) {
        var grant = ConversionSession.require(request);
        var data = campaigns.editPage(grant, id);
        var form = id == null ? CampaignForm.empty() : CampaignForm.of(data.entries().getFirst(), data.owner().zone());
        editModel(data.owner(), grant, id, form, q, page, request, model);
        model.addAttribute("campaignForm", form);
        return EDITOR;
    }

    @PostMapping({"/new", "/{id}/edit"})
    public String save(@PathVariable(required = false) Long id,
                       @ModelAttribute CampaignForm campaignForm, BindingResult errors,
                       @RequestParam(required = false) String csrf, HttpServletRequest request,
                       HttpServletResponse response, Model model, RedirectAttributes flash) {
        var grant = ConversionSession.require(request);
        grant.requireCsrf(csrf);
        var data = campaigns.editPage(grant, id);
        editModel(data.owner(), grant, id, campaignForm, null, 1, request, model);
        try {
            if (errors.hasErrors()) {
                throw new CampaignCopy.Invalid("conversion.error.form");
            }
            var requested = campaignForm.products() == null ? List.<Long>of() : campaignForm.products();
            var products = Set.copyOf(requested);
            var complementId = campaignForm.complementId();
            catalog.validateSelection(grant.storeId(), products, complementId);
            var copy = CampaignCopy.from(campaignForm.title(), campaignForm.message(), campaignForm.background(),
                    campaignForm.foreground());
            var banner = campaignForm.bannerEnabled() ? CampaignBanner.from(campaignForm.bannerStarts(),
                    campaignForm.bannerEnds(), campaignForm.bannerUrl(), campaignForm.bannerLabel(),
                    campaignForm.bannerCountdown(), campaignForm.shippingCondition(), copy, data.owner().zone()) : null;
            campaigns.save(grant, id, campaignForm.revision(), copy, products, complementId, banner);
            flash.addFlashAttribute("notice", "conversion.notice.saved");
            return HOME;
        } catch (CampaignCopy.Invalid ex) {
            model.addAttribute("error", ex.getMessage());
            response.setStatus("conversion.error.stale".equals(ex.getMessage()) ? 409 : 422);
            return EDITOR;
        }
    }

    @PostMapping("/{id}/publish")
    public String publish(@PathVariable long id, @RequestParam long revision, @RequestParam(required = false) String csrf,
                          HttpServletRequest request, RedirectAttributes flash) {
        var grant = ConversionSession.require(request);
        grant.requireCsrf(csrf);
        try {
            campaigns.publish(grant, id, revision);
            flash.addFlashAttribute("notice", "conversion.notice.published");
        } catch (CampaignCopy.Invalid ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return HOME;
    }

    @PostMapping("/{id}/pause")
    public String pause(@PathVariable long id, @RequestParam(required = false) String csrf,
                        HttpServletRequest request, RedirectAttributes flash) {
        var grant = ConversionSession.require(request);
        grant.requireCsrf(csrf);
        campaigns.pause(grant, id);
        flash.addFlashAttribute("notice", "conversion.notice.paused");
        return HOME;
    }

    @PostMapping("/revoke")
    public String revoke(@RequestParam(required = false) String csrf, HttpServletRequest request) {
        var grant = ConversionSession.require(request);
        grant.requireCsrf(csrf);
        campaigns.revoke(grant);
        boolean fixture = access.fixtureEnabled(grant.storeId());
        request.getSession(false).invalidate();
        return fixture ? "redirect:/local/homologacao" : "redirect:/admin";
    }

    @ExceptionHandler({ResponseStatusException.class, DataAccessException.class})
    public String unavailable(Exception error, HttpServletResponse response, Model model) {
        HttpStatus status = HttpStatus.SERVICE_UNAVAILABLE;
        if (error instanceof ResponseStatusException rejected) {
            status = HttpStatus.valueOf(rejected.getStatusCode().value());
        }
        response.setHeader("Cache-Control", "no-store");
        response.setStatus(status.value());
        model.addAttribute("error", switch (status) {
            case FORBIDDEN -> "conversion.error.access";
            case NOT_FOUND -> "conversion.error.missing";
            default -> "conversion.error.unavailable";
        });
        return "conversion/unavailable";
    }

    private void editModel(ConversionCampaigns.Owner owner, ConversionSession grant, Long id,
                           CampaignForm form, String query, int pageNumber,
                           HttpServletRequest request, Model model) {
        page(owner, grant, request, model);
        model.addAttribute("campaignId", id);
        var catalogPage = catalog.page(grant.storeId(), pageNumber, query);
        // Selected products outside this page stay checked instead of being dropped on save.
        var items = new ArrayList<>(catalogPage.items());
        var present = items.stream().map(ProductSummary::id).collect(Collectors.toSet());
        if (form != null && form.products() != null) {
            form.products().stream().filter(productId -> !present.contains(productId))
                    .forEach(productId -> items.add(catalog.summary(grant.storeId(), productId)));
        }
        model.addAttribute("catalog", items);
        model.addAttribute("catalogPage", catalogPage);
        model.addAttribute("catalogQuery", query == null ? "" : query);
        model.addAttribute("offerChoices", offerChoices(grant.storeId(), items, form));
        model.addAttribute("currency", catalog.context(grant.storeId()).currency());
    }

    private List<ConversionFixture.Offer> offerChoices(long storeId, List<ProductSummary> items, CampaignForm form) {
        var choices = new ArrayList<ConversionFixture.Offer>();
        for (var item : items) {
            // Fixture offers carry price/stock for the preview; real offers resolve lazily
            // only for the selected complement, never one API call per catalog row.
            var offer = access.fixtureEnabled(storeId) ? catalog.offer(storeId, item.id()) : null;
            choices.add(offer != null ? offer
                    : new ConversionFixture.Offer(item.id(), item.name(), item.imageUrl(), null, false, List.of()));
        }
        if (form != null && form.complementId() != null
                && choices.stream().noneMatch(choice -> choice.id() == form.complementId())) {
            var selected = catalog.offer(storeId, form.complementId());
            choices.add(selected != null ? selected : new ConversionFixture.Offer(form.complementId(),
                    catalog.summary(storeId, form.complementId()).name(), null, null, false, List.of()));
        }
        return choices;
    }

    static Locale page(ConversionCampaigns.Owner owner, ConversionSession grant, HttpServletRequest request,
                               Model model) {
        var locale = StoreLocale.forCountry(owner.country());
        request.setAttribute(AppLocaleResolver.REQUEST_KEY, locale);
        model.addAttribute("newMerchantUi", true);
        model.addAttribute("conversionStoreName", owner.name());
        model.addAttribute("csrf", grant.csrf());
        model.addAttribute("zone", owner.zone());
        return locale;
    }

    public record Row(ConversionCampaigns.CampaignView campaign, String publishedAt) {}

    public record CampaignForm(String title, String message, String background, String foreground, List<Long> products,
                               long revision, Long complementId, boolean bannerEnabled, String bannerStarts,
                               String bannerEnds, String bannerUrl, String bannerLabel, boolean bannerCountdown,
                               String shippingCondition) {
        private static final DateTimeFormatter LOCAL_MINUTE = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm");
        static CampaignForm empty() {
            return new CampaignForm("", "", BACKGROUND, FOREGROUND, List.of(), 0, null, false, null, null, null, null, false, null);
        }

        static CampaignForm of(ConversionCampaigns.CampaignView view, ZoneId zone) {
            var copy = view.draft();
            var banner = view.banner();
            return new CampaignForm(copy.title(), copy.message(), copy.background(), copy.foreground(),
                    List.copyOf(view.products()), view.revision(), view.complementId(), banner != null,
                    banner == null ? null : local(banner.startsAt(), zone), banner == null ? null : local(banner.endsAt(), zone),
                    banner == null ? null : banner.linkUrl(), banner == null ? null : banner.linkLabel(),
                    banner != null && Boolean.TRUE.equals(banner.countdown()), banner == null ? null : banner.shippingCondition());
        }

        private static String local(Instant value, ZoneId zone) {
            return LOCAL_MINUTE.withZone(zone).format(value);
        }

        public String safeBackground() { return safeColor(background, BACKGROUND); }
        public String safeForeground() { return safeColor(foreground, FOREGROUND); }
        public boolean includes(long productId) { return products != null && products.contains(productId); }

        private static String safeColor(String color, String fallback) {
            return color != null && color.matches("#[0-9a-fA-F]{6}") ? color : fallback;
        }
    }
}
