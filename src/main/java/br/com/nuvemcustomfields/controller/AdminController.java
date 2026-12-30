package br.com.nuvemcustomfields.controller;
import java.math.BigDecimal;

import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import br.com.nuvemcustomfields.service.ImagePlanLimitException;
import br.com.nuvemcustomfields.dto.FieldForm;
import br.com.nuvemcustomfields.dto.ProductPage;
import br.com.nuvemcustomfields.dto.ProductSummary;
import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.payment.EfiGateway;
import br.com.nuvemcustomfields.payment.PaymentGatewayException;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.IntegrationLogService;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import br.com.nuvemcustomfields.service.NicheTemplateService;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import br.com.nuvemcustomfields.service.PlanLimitService;
import br.com.nuvemcustomfields.service.MerchantNewsService;
import br.com.nuvemcustomfields.service.PersonalizationAdminService;
import br.com.nuvemcustomfields.i18n.Messages;
import br.com.nuvemcustomfields.service.ReportService;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.validation.BindingResult;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.text.Collator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Controller
public class AdminController {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    private br.com.nuvemcustomfields.service.CurrencyEstimateService currencyEstimates;
    @org.springframework.beans.factory.annotation.Autowired
    public void setCurrencyEstimates(br.com.nuvemcustomfields.service.CurrencyEstimateService service) { this.currencyEstimates = service; }

    private br.com.nuvemcustomfields.service.OrderProductionService orderProductionService;
    @org.springframework.beans.factory.annotation.Autowired
    public void setOrderProductionService(br.com.nuvemcustomfields.service.OrderProductionService service) { this.orderProductionService = service; }

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminController.class);

    private final AdminStoreService adminStoreService;
    private final IntegrationLogService integrationLogService;
    private final NuvemshopApiClient apiClient;
    private final NicheTemplateService nicheTemplateService;
    private final PlanLimitService planLimitService;
    private final PersonalizationAdminService personalizationAdminService;
    private final ReportService reportService;
    private final NuvemshopProperties nuvemshopProperties;
    private final PaymentSubscriptionService paymentSubscriptionService;
    private final Messages messages;
    private final MerchantNewsService merchantNews;
    private final FeatureAccessProperties featureAccess;

    public AdminController(
            AdminStoreService adminStoreService,
            IntegrationLogService integrationLogService,
            NuvemshopApiClient apiClient,
            NicheTemplateService nicheTemplateService,
            PlanLimitService planLimitService,
            PersonalizationAdminService personalizationAdminService,
            ReportService reportService,
            NuvemshopProperties nuvemshopProperties,
            PaymentSubscriptionService paymentSubscriptionService,
            Messages messages,
            MerchantNewsService merchantNews,
            FeatureAccessProperties featureAccess
    ) {
        this.adminStoreService = adminStoreService;
        this.integrationLogService = integrationLogService;
        this.apiClient = apiClient;
        this.nicheTemplateService = nicheTemplateService;
        this.planLimitService = planLimitService;
        this.personalizationAdminService = personalizationAdminService;
        this.reportService = reportService;
        this.nuvemshopProperties = nuvemshopProperties;
        this.paymentSubscriptionService = paymentSubscriptionService;
        this.messages = messages;
        this.merchantNews = merchantNews;
        this.featureAccess = featureAccess;
    }

    @ModelAttribute("nuvemshopClientId")
    public String nuvemshopClientId() {
        return nuvemshopProperties.clientId();
    }

    @ExceptionHandler(HttpClientErrorException.Unauthorized.class)
    public String invalidAccessToken(HttpClientErrorException.Unauthorized ex, HttpSession session) {
        Object storeId = session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY);
        LOGGER.warn(
                "admin.api.unauthorized store_id={} action=reconnect message={}",
                storeId,
                ex.getMessage()
        );
        return "redirect:" + AdminStoreConnectionController.PATH;
    }

    @GetMapping("/admin")
    public String index(HttpSession session, Model model) {
        Store store = adminStoreService.requireCurrentStore(session);
        if (reconcilePendingEfi(store.getStoreId(), true)) {
            store = adminStoreService.requireCurrentStore(session);
        }
        LOGGER.debug("admin.index.open store_id={}", store.getStoreId());
        var rules = personalizationAdminService.listRules(store.getStoreId());
        var configuredFields = personalizationAdminService.countFields(store.getStoreId());
        var homeProducts = rules.stream().limit(3).toList();
        model.addAttribute("store", store);
        model.addAttribute("rules", rules);
        model.addAttribute("merchantNews", merchantNews.forStore(store));
        model.addAttribute("configuredFields", configuredFields);
        model.addAttribute("setupRule", rules.isEmpty() ? null : rules.get(0));
        model.addAttribute("homeProducts", homeProducts);
        model.addAttribute("homeProductImages", configuredFields > 0 && store.getLayoutVersion() == 2
                && featureAccess.allows(store.getStoreId(), FeatureAccessProperties.Feature.MERCHANT_INTERFACE_PREVIEW)
                ? homeProductImages(store, homeProducts) : Map.of());
        model.addAttribute("usage", planLimitService.usage(store, 0));
        model.addAttribute("backofficeStoreMode", Boolean.TRUE.equals(session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY)));
        LOGGER.debug("admin.index.loaded store_id={} rules_count={}", store.getStoreId(), rules.size());
        return "admin/index";
    }

    private Map<Long, String> homeProductImages(Store store, List<PersonalizationRule> products) {
        try {
            return apiClient.productImages(store, products.stream().map(PersonalizationRule::getProductId).toList());
        } catch (RestClientException ex) {
            LOGGER.debug("admin.index.product_images.unavailable store_id={} error={}",
                    store.getStoreId(), ex.getClass().getSimpleName());
            return Map.of();
        }
    }

    @GetMapping("/admin/settings/style")
    public String styleSettings(HttpSession session, Model model) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.debug("admin.settings.style.open store_id={}", store.getStoreId());
        model.addAttribute("store", store);
        return "admin/style-settings";
    }

    @PostMapping("/admin/settings/style")
    public String updateStyleSettings(
            @RequestParam(required = false) String productTextColor,
            @RequestParam(defaultValue = "false") boolean clearProductTextColor,
            @RequestParam(required = false) String checkoutTextColor,
            @RequestParam(defaultValue = "false") boolean clearCheckoutTextColor,
            @RequestParam(required = false) String cartTextColor,
            @RequestParam(defaultValue = "false") boolean clearCartTextColor,
            HttpSession session,
            RedirectAttributes redirectAttributes
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.info("admin.settings.style.update store_id={}", store.getStoreId());
        try {
            adminStoreService.updateStyleSettings(
                    store,
                    productTextColor,
                    clearProductTextColor,
                    checkoutTextColor,
                    clearCheckoutTextColor,
                    cartTextColor,
                    clearCartTextColor
            );
            redirectAttributes.addFlashAttribute("message", messages.get("flash.style.saved"));
        } catch (IllegalArgumentException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/admin/settings/style";
    }

    @GetMapping("/admin/help")
    public String help(HttpSession session, Model model) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.debug("admin.help.open store_id={}", store.getStoreId());
        model.addAttribute("store", store);
        model.addAttribute("logs", integrationLogService.recentImportant(store.getStoreId()));
        return "admin/help";
    }

    @GetMapping("/admin/dashboard")
    public String dashboard(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "") String orderNumber,
            @RequestParam(required = false) Long orderId,
            HttpSession session,
            Model model
    ) {
        if (orderId != null && orderId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.debug("admin.dashboard.open store_id={}", store.getStoreId());
        model.addAttribute("store", store);
        String number = orderNumber.strip().replaceFirst("^#(?=[0-9])", "");
        boolean hasUltraProduction = br.com.nuvemcustomfields.service.OrderProductionService.allowed(store)
                && orderProductionService != null;
        boolean ultraProduction = hasUltraProduction && orderId == null && number.isEmpty();
        model.addAttribute("orderNumber", number);
        model.addAttribute("orderId", orderId);
        model.addAttribute("hasUltraProduction", hasUltraProduction);
        model.addAttribute("productionHistoryAvailable", hasUltraProduction);
        model.addAttribute("isUltraProduction", ultraProduction);
        model.addAttribute("productionUpdatesEnabled",
                ultraProduction && releaseFlags.enabled(GlobalReleaseFlags.Flag.ULTRA_PRODUCTION));
        if (!ultraProduction) {
            model.addAttribute("summary", orderId == null
                    ? (number.isEmpty() ? reportService.dashboard(store) : reportService.dashboard(store, number))
                    : reportService.dashboardForOrders(store, List.of(orderId)));
            return "admin/dashboard";
        }
        var today = java.time.LocalDate.now(br.com.nuvemcustomfields.service.OrderProductionService.PRODUCTION_ZONE);
        var defaultWindow = br.com.nuvemcustomfields.service.OrderProductionService.Window.resolve(null, null, today);
        model.addAttribute("productionToday", today.toString());
        model.addAttribute("productionStates", br.com.nuvemcustomfields.entity.OrderProductionStatus.State.values());
        model.addAttribute("productionFrom", (from == null || from.isBlank()) ? defaultWindow.from().toString() : from.strip());
        model.addAttribute("productionTo", (to == null || to.isBlank()) ? defaultWindow.to().toString() : to.strip());
        model.addAttribute("productionStatus", (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status.strip())) ? "" : status.strip().toUpperCase(Locale.ROOT));
        model.addAttribute("productionHasFiles", false);
        try {
            var window = br.com.nuvemcustomfields.service.OrderProductionService.parseWindow(from, to, today);
            var statusFilter = br.com.nuvemcustomfields.service.OrderProductionService.parseStatus(status);
            model.addAttribute("productionFrom", window.from().toString());
            model.addAttribute("productionTo", window.to().toString());
            model.addAttribute("productionStatus", statusFilter == null ? "" : statusFilter.name());
            var orders = orderProductionService.list(store, window, statusFilter);
            var summaries = orders.stream().map(br.com.nuvemcustomfields.service.OrderProductionService.Order::details).toList();
            boolean hasFiles = orders.stream().anyMatch(order -> order.details().items().stream()
                    .anyMatch(item -> item.fieldGroups().stream().anyMatch(field -> !field.files().isEmpty())));
            model.addAttribute("summary", reportService.dashboardSummary(store, true, null, summaries));
            model.addAttribute("productionOrders", orders);
            model.addAttribute("productionHasFiles", hasFiles);
        } catch (org.springframework.web.server.ResponseStatusException ex) {
            String reasonKey = ex.getReason();
            if ("admin.dashboard.orders.unavailable".equals(reasonKey)) {
                model.addAttribute("summary", reportService.dashboardSummary(store, false, null, List.of()));
            } else if ("admin.dashboard.orders.load_failed".equals(reasonKey)) {
                model.addAttribute("summary", reportService.dashboardSummary(store, false, "load_failed", List.of()));
            } else {
                model.addAttribute("summary", reportService.dashboardSummary(store, true, null, List.of()));
                model.addAttribute("productionError", reasonKey != null ? messages.get(reasonKey) : messages.get("admin.dashboard.orders.load_failed"));
            }
            model.addAttribute("productionOrders", List.of());
        }
        return "admin/dashboard";
    }

    @GetMapping("/admin/billing")
    public String billing(HttpSession session, Model model, HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        boolean available = paymentSubscriptionService.available(store);
        boolean expired = expirePendingCheckoutIfDue(store.getStoreId());
        boolean reconciled = reconcilePendingEfi(store.getStoreId(), false);
        if (expired || reconciled) {
            store = adminStoreService.requireCurrentStore(session);
        }
        var subscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
        if (subscription != null && (subscription.getUpgradePlan() != null
                || (subscription.getProvider() == PaymentProviderType.EFI_PIX
                    && subscription.getStatus() == PaymentSubscriptionStatus.PENDING
                    && !subscription.isCancellationPending()))) {
            try {
                paymentSubscriptionService.reconcile(store.getStoreId());
                store = adminStoreService.requireCurrentStore(session);
                subscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
            } catch (RuntimeException ex) {
                LOGGER.warn("payments.upgrade.reconcile_pending store_id={} type={}", store.getStoreId(), ex.getClass().getSimpleName());
            }
        }
        model.addAttribute("store", store);
        model.addAttribute("usage", planLimitService.usage(store, 0));
        model.addAttribute("planDefinitions", planLimitService.planDefinitions());
        model.addAttribute("billingEnabled", paymentSubscriptionService.anyGatewayEnabled());
        model.addAttribute("billingAvailable", available);
        model.addAttribute("reactivationPlan", paymentSubscriptionService.reactivationPlan(store.getStoreId()).orElse(null));
        boolean dodoTest = subscription != null && subscription.isAccessActive()
                ? subscription.getProvider().isDodo()
                : paymentSubscriptionService.provider(store).map(PaymentProviderType::isDodo).orElse(false);
        model.addAttribute("dodoTestGateway", dodoTest);
        model.addAttribute("essentialAvailable", !dodoTest || paymentSubscriptionService.planAvailable(store, PlanType.PREMIUM));
        model.addAttribute("proAvailable", !dodoTest || paymentSubscriptionService.planAvailable(store, PlanType.PREMIUM_PLUS));
        String billingCurrency = available ? paymentSubscriptionService.currency(store) : "";
        model.addAttribute("premiumPrice", formatBillingPrice(billingCurrency,
                paymentSubscriptionService.amount(store, PlanType.PREMIUM)));
        model.addAttribute("premiumPlusPrice", formatBillingPrice(billingCurrency,
                paymentSubscriptionService.amount(store, PlanType.PREMIUM_PLUS)));
        boolean ultraAvailable = paymentSubscriptionService.planAvailable(store, PlanType.PREMIUM_ULTRA);
        model.addAttribute("ultraAvailable", ultraAvailable);
        model.addAttribute("premiumUltraPrice", ultraAvailable ? formatBillingPrice(billingCurrency,
                paymentSubscriptionService.amount(store, PlanType.PREMIUM_ULTRA)) : "");
        model.addAttribute("canUpgrade", subscription != null && subscription.getProvider() != PaymentProviderType.EFI_PIX && !subscription.getProvider().isDodo()
                && subscription.getProvider() != PaymentProviderType.STRIPE && subscription.isAccessActive()
                && subscription.getStatus() == PaymentSubscriptionStatus.ACTIVE
                && !subscription.isCancellationPending() && subscription.getCancellationEffectiveAt() == null
                && !subscription.isWinbackRestorePending() && subscription.getUpgradePlan() == null
                && !subscription.isUpgradePaymentPending() && !store.isCourtesyPremium());
        model.addAttribute("paymentSubscription", subscription);
        UUID pixCancelToken = EfiPixCheckoutController.prepareCancellation(session, store.getStoreId(), subscription);
        if (pixCancelToken != null) {
            response.setHeader("Cache-Control", "no-store");
            model.addAttribute("pixCancelToken", pixCancelToken);
        }
        model.addAttribute("paymentMethodUpdate", subscription != null && subscription.needsPaymentMethodUpdate());
        model.addAttribute("analyticsCurrency", billingCurrency);
        model.addAttribute("analyticsProvider", subscription != null && subscription.isAccessActive()
                ? subscription.getProvider().name() : paymentSubscriptionService.provider(store).map(Enum::name).orElse(null));
        model.addAttribute("analyticsSandbox", paymentSubscriptionService.analyticsSandbox(store));
        var localEstimates = new java.util.HashMap<String, String>();
        java.time.LocalDate estimateDate = null;
        if (currencyEstimates != null && available) {
            for (var plan : java.util.List.of(PlanType.PREMIUM, PlanType.PREMIUM_PLUS, PlanType.PREMIUM_ULTRA)) {
                var estimate = currencyEstimates.estimate(store.getStoreCountryCode(), billingCurrency, paymentSubscriptionService.amount(store, plan));
                if (estimate.isPresent()) { localEstimates.put(plan.name(), estimate.get().formatted()); estimateDate = estimate.get().date(); }
            }
        }
        model.addAttribute("billingEstimates", localEstimates);
        model.addAttribute("billingEstimateDate", estimateDate);
        model.addAttribute("billingError", subscription == null || subscription.getLastError() == null ? null
                : messages.get("admin.billing.checkout.error"));
        return "admin/billing";
    }

    @PostMapping("/admin/billing/payment-method")
    public String updatePaymentMethod(HttpSession session, RedirectAttributes flash,
                                      jakarta.servlet.http.HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        response.setHeader("Cache-Control", "no-store");
        try {
            return "redirect:" + paymentSubscriptionService.paymentMethodPortal(store.getStoreId());
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.portal.failed store_id={} type={}", store.getStoreId(), ex.getClass().getSimpleName());
            flash.addFlashAttribute("error", messages.get("admin.billing.payment.method.error"));
            return "redirect:/admin/billing";
        }
    }

    @PostMapping({"/admin/billing/subscribe", "/admin/billing/checkout"})
    public String subscribe(@RequestParam PlanType plan,
                            HttpSession session, RedirectAttributes redirectAttributes,
                            jakarta.servlet.http.HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            var activeSubscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
            if (activeSubscription != null && activeSubscription.needsPaymentMethodUpdate())
                return updatePaymentMethod(session, redirectAttributes, response);
            if (!paymentSubscriptionService.anyGatewayEnabled()) {
                redirectAttributes.addFlashAttribute("error", messages.get("admin.billing.paused"));
                return "redirect:/admin/billing";
            }
            if (!paymentSubscriptionService.available(store)) {
                redirectAttributes.addFlashAttribute("error", messages.get("admin.billing.unavailable"));
                return "redirect:/admin/billing";
            }
            if (activeSubscription != null && activeSubscription.isAccessActive()
                    && activeSubscription.getStatus() != PaymentSubscriptionStatus.CANCELED) {
                if (!plan.isUpgradeFrom(store.getPlan())) {
                    throw new IllegalArgumentException("Selecione um plano superior ao plano atual.");
                }
                return "redirect:/admin/billing/upgrade?plan=" + plan.name();
            }
            if (paymentSubscriptionService.provider(store).orElse(null) == PaymentProviderType.EFI) {
                return "redirect:/admin/billing/pay?plan=" + plan.name();
            }
            if (paymentSubscriptionService.provider(store).map(PaymentProviderType::isDodo).orElse(false))
                return "redirect:/admin/billing/pay/dodo?plan="+plan.name();
            return "redirect:" + paymentSubscriptionService.startCheckout(store.getStoreId(), plan);
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.checkout.failed store_id={} plan={} type={}", store.getStoreId(), plan, ex.getClass().getSimpleName());
            redirectAttributes.addFlashAttribute("error", messages.get("admin.billing.checkout.error"));
            return "redirect:/admin/billing";
        }
    }

    @GetMapping("/admin/billing/upgrade")
    public String upgradePage(@RequestParam PlanType plan, HttpSession session, Model model, HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        var subscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
        if (subscription == null || !subscription.isAccessActive() || !plan.isUpgradeFrom(subscription.getPlan())
                || !paymentSubscriptionService.planAvailable(store, plan)) {
            return "redirect:/admin/billing";
        }

        if (subscription.getProvider() == PaymentProviderType.EFI)
            return "redirect:/admin/billing/upgrade/efi?plan=" + plan.name();
        model.addAttribute("store", store);
        model.addAttribute("targetPlan", plan);
        model.addAttribute("analyticsCurrency", subscription.getCurrency());
        model.addAttribute("analyticsProvider", subscription.getProvider().name());
        model.addAttribute("analyticsSandbox", subscription.getProviderEnvironment() == br.com.nuvemcustomfields.entity.PaymentEnvironment.SANDBOX);
        model.addAttribute("analyticsRecurringAmount", paymentSubscriptionService.upgradeAmount(store, plan));
        response.setHeader("Cache-Control", "no-store");
        BigDecimal amount = paymentSubscriptionService.upgradeAmount(store, plan);
        model.addAttribute("amount", amount);
        model.addAttribute("targetPrice", formatBillingPrice(subscription.getCurrency(), amount));
        model.addAttribute("currentPrice", formatBillingPrice(subscription.getCurrency(), subscription.getAmountValue()));
        model.addAttribute("nextPaymentAt", subscription.getNextPaymentAt());
        model.addAttribute("creemUpgrade", subscription.getProvider() == PaymentProviderType.CREEM);
        return "admin/billing-upgrade";
    }

    @PostMapping("/admin/billing/upgrade")
    public String upgrade(@RequestParam PlanType plan, @RequestParam BigDecimal amount, HttpSession session, RedirectAttributes redirectAttributes) {
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            var subscription = paymentSubscriptionService.find(store.getStoreId()).orElseThrow();

            if (subscription.getProvider() == PaymentProviderType.EFI)
                return "redirect:/admin/billing/upgrade/efi?plan=" + plan.name();
            boolean confirmed = paymentSubscriptionService.upgrade(store.getStoreId(), plan, amount);
            redirectAttributes.addFlashAttribute("message", messages.get(confirmed
                    ? "admin.billing.upgrade.success" : "admin.billing.upgrade.pending"));
            return "redirect:/admin/billing";
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.upgrade.response_deferred store_id={} target_plan={} type={}",
                    store.getStoreId(), plan, ex.getClass().getSimpleName());
            try {
                var current = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
                if (current != null && current.getProvider() == PaymentProviderType.CREEM) {
                    boolean confirmed = current.getPlan() == plan && current.getUpgradePlan() == null
                            && current.isAccessActive() && current.getStatus() == PaymentSubscriptionStatus.ACTIVE;
                    if (confirmed || current.getUpgradePlan() != null) {
                        redirectAttributes.addFlashAttribute("message", messages.get(confirmed
                                ? "admin.billing.upgrade.success" : "admin.billing.upgrade.pending"));
                        return "redirect:/admin/billing";
                    }
                }
            } catch (RuntimeException lookupFailure) {
                LOGGER.warn("payments.upgrade.status_unavailable store_id={} type={}",
                        store.getStoreId(), lookupFailure.getClass().getSimpleName());
            }
            redirectAttributes.addFlashAttribute("error", merchantError(ex));
            return "redirect:/admin/billing";
        }
    }

    @GetMapping("/admin/billing/pay")
    public String efiPaymentPage(@RequestParam PlanType plan, @RequestParam(required = false) String couponCode,
                                 HttpSession session, Model model,
                                 HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        if (paymentSubscriptionService.provider(store).orElse(null) != PaymentProviderType.EFI
                || !paymentSubscriptionService.available(store)
                || plan == null || !plan.isBillable()) return "redirect:/admin/billing";
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("store", store);
        model.addAttribute("plan", plan);
        var quote = paymentSubscriptionService.efiQuote(store, plan);
        if (couponCode != null && !couponCode.isBlank()) {
            try { quote = paymentSubscriptionService.efiQuote(store, plan, couponCode); }
            catch (IllegalArgumentException ex) {
                model.addAttribute("couponError", ex.getMessage());
                quote = new br.com.nuvemcustomfields.service.WinbackDiscountService.Quote(null, quote.regularAmount(), quote.regularAmount());
            }
        }
        model.addAttribute("enteredCouponCode", couponCode == null || couponCode.isBlank() ? quote.code() : couponCode);
        model.addAttribute("quotedRegularAmount", quote.regularAmount());
        model.addAttribute("couponCode", quote.code());
        model.addAttribute("analyticsProvider", "EFI");
        model.addAttribute("analyticsCurrency", "BRL");
        model.addAttribute("analyticsRecurringAmount", quote.regularAmount());
        model.addAttribute("discounted", quote.discounted());
        model.addAttribute("amount", quote.firstAmount());
        model.addAttribute("formattedAmount", NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"))
                .format(quote.firstAmount()));
        model.addAttribute("formattedRegularAmount", NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"))
                .format(quote.regularAmount()));
        model.addAttribute("formattedDiscountAmount", NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"))
                .format(quote.regularAmount().subtract(quote.firstAmount())));
        model.addAttribute("payeeCode", paymentSubscriptionService.efiPayeeCode());
        model.addAttribute("efiEnvironment", paymentSubscriptionService.efiSandbox() ? "sandbox" : "production");
        return "admin/billing-payment";
    }

    @GetMapping("/admin/billing/reactivate")
    public String reactivatePage(@RequestParam(required = false) Long storeId, HttpSession session, Model model,
                                 HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        if (storeId != null && !storeId.equals(store.getStoreId())) return "redirect:/admin/billing";
        var previous = paymentSubscriptionService.reactivationPlan(store.getStoreId());
        if (previous.isEmpty()) return "redirect:/admin/billing";
        String view = efiPaymentPage(previous.get(), null, session, model, response);
        model.addAttribute("reactivation", true);
        return view;
    }

    @PostMapping("/admin/billing/reactivate")
    public String reactivateEfi(@RequestParam PlanType plan, @RequestParam String payerName,
            @RequestParam String cpf, @RequestParam String payerEmail, @RequestParam String phone,
            @RequestParam String birth, @RequestParam String paymentToken, @RequestParam(required = false) String couponCode,
            HttpSession session, RedirectAttributes flash) {
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            paymentSubscriptionService.reactivateWithEfi(store.getStoreId(), plan,
                new EfiGateway.EfiPayer(payerName, cpf.replaceAll("\\D", ""), payerEmail, normalizeEfiPhone(phone), birth), paymentToken, couponCode);
            return "redirect:/admin/billing/processing";
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.efi.reactivation_failed store_id={} type={}", store.getStoreId(), ex.getClass().getSimpleName());
            flash.addFlashAttribute("error", merchantError(ex));
            return "redirect:/admin/billing/reactivate";
        }
    }

    @PostMapping("/admin/billing/pay")
    public String payWithEfi(@RequestParam PlanType plan,
                             @RequestParam String payerName, @RequestParam String cpf,
                             @RequestParam String payerEmail, @RequestParam String phone,
                             @RequestParam String birth, @RequestParam String paymentToken,
                             @RequestParam(required = false) String couponCode,
                             @RequestParam(required = false) BigDecimal quotedFirstAmount,
                             @RequestParam(required = false) BigDecimal quotedRegularAmount,
                             HttpSession session, RedirectAttributes redirectAttributes) {
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            if (couponCode != null && !couponCode.isBlank() && (quotedFirstAmount == null || quotedRegularAmount == null))
                throw new IllegalArgumentException("Aplique o cupom e confira os valores antes de pagar.");
            paymentSubscriptionService.payWithEfi(store.getStoreId(), plan,
                    new EfiGateway.EfiPayer(payerName, cpf.replaceAll("\\D", ""), payerEmail,
                            normalizeEfiPhone(phone), birth), paymentToken, couponCode, quotedFirstAmount, quotedRegularAmount);
            return "redirect:/admin/billing/processing";
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.efi.failed store_id={} plan={} type={}", store.getStoreId(), plan,
                    ex.getClass().getSimpleName());
            redirectAttributes.addFlashAttribute("error", merchantError(ex));
            redirectAttributes.addAttribute("plan", plan.name());
            if (couponCode != null && !couponCode.isBlank()) redirectAttributes.addAttribute("couponCode", couponCode);
            return "redirect:/admin/billing/pay";
        }
    }

    @GetMapping("/admin/billing/processing")
    public String paymentProcessing(HttpSession session, Model model, HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        response.setHeader("Cache-Control", "no-store");
        if (paymentSubscriptionService.find(store.getStoreId()).isEmpty()) return "redirect:/admin/billing";
        model.addAttribute("store", store);
        return "admin/billing-processing";
    }

    @GetMapping("/admin/billing/status")
    @ResponseBody
    public Map<String, String> paymentStatus(HttpSession session, HttpServletResponse response) {
        Store store = adminStoreService.requireCurrentStore(session);
        response.setHeader("Cache-Control", "no-store");
        expirePendingCheckoutIfDue(store.getStoreId());
        reconcilePendingEfi(store.getStoreId(), false);
        var subscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
        if (subscription == null) return Map.of("state", "failed");
        if (subscription.getStatus() == PaymentSubscriptionStatus.ACTIVE && subscription.isAccessActive()) {
            return Map.of("state", "active");
        }
        if (subscription.getStatus() == PaymentSubscriptionStatus.ERROR
                || subscription.getStatus() == PaymentSubscriptionStatus.CANCELED
                || subscription.getStatus() == PaymentSubscriptionStatus.PAUSED
                || "unpaid".equalsIgnoreCase(subscription.getLastPaymentStatus())) {
            return Map.of("state", "failed");
        }
        return Map.of("state", "pending");
    }

    static String normalizeEfiPhone(String phone) {
        String digits = phone.replaceAll("\\D", "");
        if (digits.startsWith("55") && digits.length() >= 12 && digits.length() <= 13) {
            return digits.substring(2);
        }
        return digits;
    }

    @GetMapping("/admin/billing/return")
    public String billingReturn(HttpSession session, RedirectAttributes redirectAttributes) {
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            if (paymentSubscriptionService.find(store.getStoreId()).isPresent()) {
                paymentSubscriptionService.reconcile(store.getStoreId());
            }
        } catch (RuntimeException ex) {
            LOGGER.info("payments.return.awaiting_webhook store_id={} message={}", store.getStoreId(), ex.getMessage());
        }
        redirectAttributes.addFlashAttribute("message", messages.get("admin.billing.processing"));
        return "redirect:/admin/billing";
    }

    @GetMapping("/admin/billing/cancel")
    public String cancellationPage(HttpSession session, Model model) {
        Store store = adminStoreService.requireCurrentStore(session);
        var subscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
        if (subscription == null || !subscription.isAccessActive()
                || subscription.getStatus() == PaymentSubscriptionStatus.CANCELED
                || subscription.isCancellationPending()) return "redirect:/admin/billing";
        model.addAttribute("store", store);
        model.addAttribute("paymentSubscription", subscription);
        model.addAttribute("showRefundNotice", paymentSubscriptionService.shouldShowRefundNotice(store.getStoreId()));
        return "admin/billing-cancel";
    }

    @PostMapping("/admin/billing/cancel")
    public String cancelSubscription(@RequestParam(defaultValue = "false") boolean confirm,
                                     @RequestParam(defaultValue = "") String reason,
                                     HttpSession session, RedirectAttributes redirectAttributes) {
        Store store = adminStoreService.requireCurrentStore(session);
        var subscription = paymentSubscriptionService.find(store.getStoreId()).orElse(null);
        if (!confirm) {
            redirectAttributes.addFlashAttribute("error", messages.get("admin.billing.cancel.confirm.required"));
            return "redirect:/admin/billing";
        }
        if (subscription == null || !subscription.isAccessActive()
                || subscription.getStatus() == PaymentSubscriptionStatus.CANCELED
                || subscription.isCancellationPending()) {
            redirectAttributes.addFlashAttribute("error", messages.get("admin.billing.cancel.unavailable"));
            return "redirect:/admin/billing";
        }
        if (reason.strip().length() > 2000) {
            redirectAttributes.addFlashAttribute("error", messages.get("admin.billing.cancel.reason.invalid"));
            redirectAttributes.addFlashAttribute("cancellationReason", reason.length() <= 2000 ? reason : reason.substring(0, 2000));
            return "redirect:/admin/billing/cancel";
        }
        try {
            paymentSubscriptionService.cancel(store.getStoreId(), reason);
            redirectAttributes.addFlashAttribute("message", messages.get("admin.billing.cancelled"));
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/admin/billing";
    }

    @GetMapping("/admin/products")
    public String products(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(required = false) String q,
            HttpSession session,
            Model model
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.debug("admin.products.open store_id={} page={}", store.getStoreId(), page);
        var productPage = apiClient.listProducts(store, page, NuvemshopApiClient.DEFAULT_PER_PAGE, q);
        var rules = personalizationAdminService.listRules(store.getStoreId());
        var configuredFieldProductIds = personalizationAdminService.configuredFieldProductIds(store.getStoreId());
        model.addAttribute("store", store);
        model.addAttribute("productPage", productPage);
        model.addAttribute("products", prioritizedProducts(productPage, rules, configuredFieldProductIds));
        model.addAttribute("rules", rules);
        model.addAttribute("configuredProductIds", configuredProductIds(rules));
        model.addAttribute("configuredFieldProductIds", configuredFieldProductIds);
        model.addAttribute("configuredFields", personalizationAdminService.countFields(store.getStoreId()));
        model.addAttribute("usage", planLimitService.usage(store, 0));
        LOGGER.debug(
                "admin.products.loaded store_id={} page={} products_count={} total_count={} rules_count={}",
                store.getStoreId(),
                productPage.page(),
                productPage.items().size(),
                productPage.totalCount(),
                rules.size()
        );
        return "admin/products";
    }

    @GetMapping("/admin/onboarding")
    public String onboarding(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(required = false) String q,
            HttpSession session,
            Model model
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.debug("admin.onboarding.open store_id={} page={}", store.getStoreId(), page);
        var productPage = apiClient.listProducts(store, page, NuvemshopApiClient.DEFAULT_PER_PAGE, q);
        var templates = nicheTemplateService.listTemplates();
        model.addAttribute("store", store);
        model.addAttribute("productPage", productPage);
        model.addAttribute("products", productPage.items());
        model.addAttribute("templates", templates);
        model.addAttribute("usage", planLimitService.usage(store, 0));
        LOGGER.debug(
                "admin.onboarding.loaded store_id={} page={} products_count={} templates_count={}",
                store.getStoreId(),
                productPage.page(),
                productPage.items().size(),
                templates.size()
        );
        return "admin/onboarding";
    }

    @PostMapping("/admin/onboarding/apply")
    public String applyTemplate(
            @RequestParam Long productId,
            @RequestParam String productName,
            @RequestParam String templateId,
            HttpSession session,
            RedirectAttributes redirectAttributes
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.info(
                "admin.onboarding.apply store_id={} product_id={} template_id={}",
                store.getStoreId(),
                productId,
                templateId
        );
        try { nicheTemplateService.requireTemplate(templateId); }
        catch(IllegalArgumentException error) {
            redirectAttributes.addFlashAttribute("error",messages.get("template.not.found"));return "redirect:/admin/onboarding";
        }
        return "redirect:/admin/templates/review?key=catalog:" + templateId + "&productId=" + productId;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private br.com.nuvemcustomfields.service.VariantPersonalizationService variantPersonalization;

    @PostMapping("/admin/products/{productId}/variants")
    public String saveVariantCondition(@PathVariable Long productId,
            @RequestParam(defaultValue = "false") boolean restricted,
            @RequestParam(required = false) List<Long> variantIds,
            @RequestParam(required = false) Long variantId,
            @RequestParam(defaultValue = "false") boolean independent, HttpSession session,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirect) {
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            variantPersonalization.save(store, productId, restricted, variantIds, independent, variantId);
            redirect.addFlashAttribute("message", messages.get("variant.saved"));
            return editorRedirect(restricted && independent ? variantId : null);
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("error", messages.get("variant.selection.invalid"));
        } catch (RuntimeException ex) {
            redirect.addFlashAttribute("error", messages.get("variant.load.failed"));
        }
        return "redirect:/admin/products/" + productId + "/fields";
    }

    @GetMapping("/admin/products/{productId}/fields")
    public String fields(
            @PathVariable Long productId,
            @RequestParam(required = false) String productName,
            @RequestParam(required = false) Long duplicateFieldId,
            @RequestParam(required = false) Long variantId,
            HttpSession session,
            Model model
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.debug("admin.fields.open store_id={} product_id={} product_name={}", store.getStoreId(), productId, productName);
        if (duplicateFieldId != null) {
            var rule = personalizationAdminService.findRuleWithFields(store.getStoreId(), productId)
                    .orElseThrow(AdminController::duplicateSourceNotFound);
            var source = rule.fieldsForVariant(variantId).stream()
                    .filter(field -> field.getId().equals(duplicateFieldId)).findFirst()
                    .orElseThrow(AdminController::duplicateSourceNotFound);
            var initial = DuplicateFieldDraft.create(source, rule.getFields(), messages.get("editor.duplicate.suffix"));
            populateFieldsModel(store, productId, model, initial, variantId);
            retainDuplicateDraft(model, duplicateFieldId);
            return "admin/fields";
        }
        if (!personalizationAdminService.hasRule(store.getStoreId(), productId) && !planLimitService.canAddProduct(store)) {
            LOGGER.warn("admin.fields.open.limit_reached store_id={} product_id={}", store.getStoreId(), productId);
            var rules = personalizationAdminService.listRules(store.getStoreId());
            var productPage = apiClient.listProducts(store, 1, NuvemshopApiClient.DEFAULT_PER_PAGE, null);
            var configuredFieldProductIds = personalizationAdminService.configuredFieldProductIds(store.getStoreId());
            model.addAttribute("store", store);
            model.addAttribute("productPage", productPage);
            model.addAttribute("products", prioritizedProducts(productPage, rules, configuredFieldProductIds));
            model.addAttribute("rules", rules);
            model.addAttribute("configuredProductIds", configuredProductIds(rules));
            model.addAttribute("configuredFieldProductIds", configuredFieldProductIds);
            model.addAttribute("configuredFields", personalizationAdminService.countFields(store.getStoreId()));
            model.addAttribute("usage", planLimitService.usage(store, 0));
            model.addAttribute("error", messages.get("flash.product.limit"));
            return "admin/products";
        }
        PersonalizationRule rule = personalizationAdminService.ensureRule(store.getStoreId(), productId, productName);
        LOGGER.info("admin.fields.rule_ready store_id={} product_id={} rule_id={}", store.getStoreId(), productId, rule.getId());
        populateFieldsModel(store, productId, model, new FieldForm(), variantId);
        return "admin/fields";
    }

    @PostMapping("/admin/products/{productId}/fields")
    public String addField(
            @PathVariable Long productId,
            @Valid @ModelAttribute("fieldForm") FieldForm fieldForm,
            BindingResult bindingResult,
            @RequestParam(required = false) Long duplicateFieldId,
            @RequestParam(required = false) Long variantId,
            HttpSession session,
            Model model,
            RedirectAttributes redirectAttributes
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        if (duplicateFieldId != null) {
            personalizationAdminService.findRuleWithFields(store.getStoreId(), productId)
                    .filter(rule -> rule.fieldsForVariant(variantId).stream().anyMatch(field -> field.getId().equals(duplicateFieldId)))
                    .orElseThrow(AdminController::duplicateSourceNotFound);
            retainDuplicateDraft(model, duplicateFieldId);
        }
        LOGGER.info("admin.fields.add store_id={} product_id={} label={}", store.getStoreId(), productId, fieldForm.getLabel());
        if (bindingResult.hasErrors()) {
            LOGGER.warn("admin.fields.add.validation_error store_id={} product_id={}", store.getStoreId(), productId);
            model.addAttribute("error", messages.get(fieldValidationError(fieldForm)));
            populateFieldsModel(store, productId, model, fieldForm, variantId);
            return "admin/fields";
        }
        PersonalizationRule rule = personalizationAdminService.requireRuleWithFields(store.getStoreId(), productId);
        validateFieldScope(store, rule, variantId);
        if (!canAddScopedField(store, rule, variantId)) {
            LOGGER.warn("admin.fields.add.limit_reached store_id={} product_id={} rule_id={}", store.getStoreId(), productId, rule.getId());
            model.addAttribute("error", messages.get("flash.field.limit"));
            populateFieldsModel(store, productId, model, fieldForm, variantId);
            return "admin/fields";
        }
        try { personalizationAdminService.addField(store.getStoreId(), productId, fieldForm, duplicateFieldId, variantId); }
        catch (IllegalArgumentException exception) {
            model.addAttribute("error", imageConfigurationError(exception));
            populateFieldsModel(store, productId, model, fieldForm, variantId);
            return "admin/fields";
        }
        LOGGER.info("admin.fields.add.done store_id={} product_id={}", store.getStoreId(), productId);
        redirectAttributes.addFlashAttribute("message", messages.get("flash.field.created"));
        redirectAttributes.addFlashAttribute("fieldSaved", true);
        return editorRedirect(variantId);
    }

    private static org.springframework.web.server.ResponseStatusException duplicateSourceNotFound() {
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
    }

    private static void retainDuplicateDraft(Model model, Long duplicateFieldId) {
        model.addAttribute("initialDraft", true);
        model.addAttribute("duplicateFieldId", duplicateFieldId);
    }

    @PostMapping("/admin/products/{productId}/fields/{fieldId}")
    public String updateField(
            @PathVariable Long productId,
            @PathVariable Long fieldId,
            @RequestParam(required = false) Long variantId,
            @Valid @ModelAttribute FieldForm fieldForm,
            BindingResult bindingResult,
            HttpSession session,
            Model model,
            RedirectAttributes redirectAttributes
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        var rule = personalizationAdminService.requireRuleWithFields(store.getStoreId(), productId);
        validateFieldScope(store, rule, variantId);
        if (rule.fieldsForVariant(variantId).stream().noneMatch(field -> fieldId.equals(field.getId()))) {
            throw duplicateSourceNotFound();
        }
        LOGGER.info("admin.fields.update store_id={} product_id={} field_id={}", store.getStoreId(), productId, fieldId);
        if (bindingResult.hasErrors()) {
            LOGGER.warn("admin.fields.update.validation_error store_id={} product_id={} field_id={}", store.getStoreId(), productId, fieldId);
            populateFieldsModel(store, productId, model, new FieldForm(), variantId);
            model.addAttribute("editedFieldId", fieldId);
            model.addAttribute("editedFieldForm", fieldForm);
            model.addAttribute("error", messages.get(fieldValidationError(fieldForm)));
            return "admin/fields";
        }
        try { personalizationAdminService.updateField(store.getStoreId(), productId, fieldId, fieldForm); }
        catch (IllegalArgumentException exception) {
            populateFieldsModel(store, productId, model, new FieldForm(), variantId);
            model.addAttribute("editedFieldId", fieldId);
            model.addAttribute("editedFieldForm", fieldForm);
            model.addAttribute("error", imageConfigurationError(exception));
            return "admin/fields";
        }
        LOGGER.info("admin.fields.update.done store_id={} product_id={} field_id={}", store.getStoreId(), productId, fieldId);
        redirectAttributes.addFlashAttribute("message", messages.get("flash.field.updated"));
        redirectAttributes.addFlashAttribute("fieldSaved", true);
        return editorRedirect(variantId);
    }

    @PostMapping("/admin/products/{productId}/fields/{fieldId}/delete")
    public String deleteField(
            @PathVariable Long productId,
            @PathVariable Long fieldId,
            @RequestParam(required = false) Long variantId,
            HttpSession session,
            RedirectAttributes redirectAttributes
    ) {
        Store store = adminStoreService.requireCurrentStore(session);
        var rule = personalizationAdminService.requireRuleWithFields(store.getStoreId(), productId);
        validateFieldScope(store, rule, variantId);
        if (rule.fieldsForVariant(variantId).stream().noneMatch(field -> fieldId.equals(field.getId()))) {
            throw duplicateSourceNotFound();
        }
        LOGGER.info("admin.fields.delete store_id={} product_id={} field_id={}", store.getStoreId(), productId, fieldId);
        try {
            personalizationAdminService.deleteField(store.getStoreId(), productId, fieldId);
        } catch (IllegalArgumentException error) {
            if (!"field.conditions.invalid".equals(error.getMessage())) throw error;
            redirectAttributes.addFlashAttribute("error", messages.get(error.getMessage()));
            return editorRedirect(variantId);
        }
        redirectAttributes.addFlashAttribute("message", messages.get("flash.field.deleted"));
        return editorRedirect(variantId);
    }

    @PostMapping("/admin/products/{productId}/delete")
    public String deleteRule(@PathVariable Long productId, HttpSession session, RedirectAttributes redirectAttributes) {
        Store store = adminStoreService.requireCurrentStore(session);
        LOGGER.info("admin.rule.delete store_id={} product_id={}", store.getStoreId(), productId);
        personalizationAdminService.deleteRule(store.getStoreId(), productId);
        redirectAttributes.addFlashAttribute("message", messages.get("flash.product.removed"));
        return "redirect:/admin/products";
    }

    private static String fieldValidationError(FieldForm form) {
        if (!form.isTemporalConfigurationValid()) return "temporal.configuration.invalid";
        if (form.isCheckboxSelectionsValid()) return "flash.field.invalid";
        return form.getFieldType() == FieldType.QUANTITY_SELECT ? "quantity.limits.invalid" : "checkbox.selections.invalid";
    }

    private String imageConfigurationError(IllegalArgumentException error) {
        if ("editor.duplicate.unavailable".equals(error.getMessage()) || "flash.field.limit".equals(error.getMessage())
                || "field.conditions.invalid".equals(error.getMessage()) || "field.conditions.unavailable".equals(error.getMessage())) {
            return messages.get(error.getMessage());
        }
        if ("temporal.configuration.invalid".equals(error.getMessage()) || "color.options.invalid".equals(error.getMessage()) || "checkbox.selections.invalid".equals(error.getMessage())
                || "quantity.plan.unavailable".equals(error.getMessage()) || "quantity.limits.invalid".equals(error.getMessage()) || "quantity.columns.invalid".equals(error.getMessage())) return messages.get(error.getMessage());
        if (error instanceof ImagePlanLimitException limit) return messages.get(limit.getMessage(), limit.arguments());
        if (("upload.unavailable".equals(error.getMessage()) || "upload.formats.invalid".equals(error.getMessage()) || "upload.formats.disabled".equals(error.getMessage()) || "upload.files.invalid".equals(error.getMessage()) || "upload.multiple.ultra".equals(error.getMessage()))) {
            LOGGER.warn("admin.field.rejected code={}", error.getMessage());
            return messages.get(error.getMessage());
        }
        return messages.get("image.options.invalid");
    }

    @PostMapping("/admin/products/{productId}/fields/order")
    @ResponseBody
    public org.springframework.http.ResponseEntity<?> reorderFields(@PathVariable Long productId,
            @RequestBody List<Long> ids, @RequestParam(required = false) Long variantId, HttpSession session, jakarta.servlet.http.HttpServletRequest request) {
        if (!"field-order".equals(request.getHeader("X-NCF-Action")))
            return org.springframework.http.ResponseEntity.badRequest().build();
        Store store = adminStoreService.requireCurrentStore(session);
        try {
            validateFieldScope(store, personalizationAdminService.requireRuleWithFields(store.getStoreId(), productId), variantId);
            personalizationAdminService.reorderFields(store.getStoreId(), productId, ids, variantId);
            return org.springframework.http.ResponseEntity.ok(java.util.Map.of("saved", true));
        } catch (IllegalArgumentException error) {
            return org.springframework.http.ResponseEntity.badRequest().body(java.util.Map.of("error", messages.get("fields.order.invalid")));
        }
    }

    private void populateFieldsModel(Store store, Long productId, Model model, FieldForm fieldForm, Long variantId) {
        PersonalizationRule rule = personalizationAdminService.requireRuleWithFields(store.getStoreId(), productId);
        LOGGER.info(
                "admin.fields.model store_id={} product_id={} rule_id={} fields_count={}",
                store.getStoreId(),
                productId,
                rule.getId(),
                rule.getFields().size()
        );
        model.addAttribute("store", store);
        model.addAttribute("rule", rule);
        model.addAttribute("expandedUploadFormats", personalizationAdminService.expandedUploads());
        model.addAttribute("fieldConditionsAvailable", personalizationAdminService.fieldConditionsAvailable(store.getStoreId()));
        Long selected = null;
        try {
            var variants = apiClient.listProductVariants(store, productId);
            model.addAttribute("productVariants", variants);
            if (rule.usesIndependentVariants()) {
                selected = variants.stream().map(NuvemshopApiClient.ProductVariant::id)
                        .filter(id -> variantId == null || variantId.equals(id)).findFirst().orElse(null);
            }
            model.addAttribute("hasProductVariants", variants.size() > 1
                    || variants.stream().anyMatch(variant -> !variant.name().isBlank()));
            var available = variants.stream().map(NuvemshopApiClient.ProductVariant::id).collect(java.util.stream.Collectors.toSet());
            model.addAttribute("missingVariantIds", rule.getVariantIds().stream().filter(id -> !available.contains(id)).toList());
        } catch (RuntimeException ex) {
            model.addAttribute("variantLoadFailed", true);
        }

        if (variantId != null && !variantId.equals(selected)) throw duplicateSourceNotFound();
        var editorFields = rule.usesIndependentVariants() && selected == null
                ? List.<br.com.nuvemcustomfields.entity.PersonalizationField>of() : rule.fieldsForVariant(selected);
        model.addAttribute("selectedVariant", selected);
        model.addAttribute("editorFields", editorFields);
        model.addAttribute("fieldTypes", FieldType.values());
        var unavailableFieldTypes = new java.util.EnumMap<FieldType, String>(FieldType.class);
        if (!store.getEffectivePlan().supportsQuantityOptions()) {
            unavailableFieldTypes.put(FieldType.QUANTITY_SELECT, messages.get("quantity.plan.unavailable"));
        }
        if (store.getEffectivePlan() != PlanType.PREMIUM_PLUS && store.getEffectivePlan() != PlanType.PREMIUM_ULTRA) {
            unavailableFieldTypes.put(FieldType.FILE_UPLOAD, messages.get("upload.unavailable"));
        }
        boolean canUseImages = planLimitService.canConfigureImageProduct(store, productId);
        if (!canUseImages) {
            unavailableFieldTypes.put(FieldType.IMAGE_SELECT,
                    planLimitService.imageProductLimit(store.getEffectivePlan()) == 0
                            ? messages.get("image.plan.unavailable")
                            : messages.get("image.plan.products.limit", planLimitService.imageProductLimit(store.getEffectivePlan())));
        }
        model.addAttribute("unavailableFieldTypes", unavailableFieldTypes);
        model.addAttribute("imagesEnabled", personalizationAdminService.imagesEnabled());
        model.addAttribute("canUseImages", canUseImages);
        model.addAttribute("imageProductLimit", planLimitService.imageProductLimit(store.getEffectivePlan()));
        model.addAttribute("imageProductsUsed", planLimitService.imageProductIds(store.getStoreId()).size());
        model.addAttribute("imageOptionLimit", planLimitService.imageOptionLimit(store.getEffectivePlan()));
        model.addAttribute("fieldForm", fieldForm);
        model.addAttribute("usage", planLimitService.usage(store, editorFields.size()));
        model.addAttribute("canAddField", (!rule.usesIndependentVariants() || selected != null)
                && canAddScopedField(store, rule, selected));
    }

    private boolean canAddScopedField(Store store, PersonalizationRule rule, Long variantId) {
        if (variantId == null) return planLimitService.canAddField(store, rule.getId());
        long limit = planLimitService.fieldLimit(store.getEffectivePlan());
        return limit < 0 || rule.fieldsForVariant(variantId).size() < limit;
    }

    private void validateFieldScope(Store store, PersonalizationRule rule, Long variantId) {
        if (rule.usesIndependentVariants() != (variantId != null) || (variantId != null
                && apiClient.listProductVariants(store, rule.getProductId()).stream()
                        .noneMatch(variant -> variantId.equals(variant.id())))) {
            throw duplicateSourceNotFound();
        }
    }

    private String editorRedirect(Long variantId) {
        return "redirect:/admin/products/{productId}/fields" + (variantId == null ? "" : "?variantId=" + variantId);
    }

    private Set<Long> configuredProductIds(Iterable<PersonalizationRule> rules) {
        return java.util.stream.StreamSupport.stream(rules.spliterator(), false)
                .map(PersonalizationRule::getProductId)
                .collect(Collectors.toSet());
    }

    static List<ProductSummary> prioritizedProducts(ProductPage page, List<PersonalizationRule> rules,
                                                     List<Long> configuredFieldProductIds) {
        Set<Long> configured = Set.copyOf(configuredFieldProductIds);
        Collator names = Collator.getInstance(Locale.forLanguageTag("pt-BR"));
        names.setStrength(Collator.PRIMARY);
        Comparator<ProductSummary> alphabetical = Comparator
                .comparing(ProductSummary::name, names)
                .thenComparing(ProductSummary::id);
        if (page.query() != null) {
            // A busca pertence a API: apenas reorganiza seus resultados, sem exibir produtos fora da busca.
            return page.items().stream()
                    .sorted(Comparator.comparing((ProductSummary product) -> !configured.contains(product.id()))
                            .thenComparing(alphabetical))
                    .toList();
        }
        List<ProductSummary> products = new ArrayList<>();
        if (page.page() == 1) {
            // Regras locais permitem mostrar todos os configurados antes da primeira pagina da API.
            for (PersonalizationRule rule : rules) {
                if (!configured.contains(rule.getProductId())) {
                    continue;
                }
                ProductSummary catalogProduct = page.items().stream()
                        .filter(product -> product.id().equals(rule.getProductId()))
                        .findFirst().orElse(null);
                if (catalogProduct != null) {
                    products.add(catalogProduct);
                    continue;
                }
                String name = rule.getProductName();
                products.add(new ProductSummary(rule.getProductId(),
                        name == null || name.isBlank() ? rule.getProductId().toString() : name));
            }
        }
        page.items().stream().filter(product -> !configured.contains(product.id())).forEach(products::add);
        return products.stream()
                .sorted(Comparator.comparing((ProductSummary product) -> !configured.contains(product.id()))
                        .thenComparing(alphabetical))
                .toList();
    }

    private boolean reconcilePendingEfi(Long storeId, boolean respectCooldown) {
        var subscription = paymentSubscriptionService.find(storeId).orElse(null);
        if (subscription == null || subscription.getProvider() != PaymentProviderType.EFI
                || subscription.getStatus() != PaymentSubscriptionStatus.PENDING
                || subscription.getProviderSubscriptionId() == null) return false;
        if (respectCooldown && subscription.getLastSyncedAt() != null
                && Duration.between(subscription.getLastSyncedAt(), Instant.now()).compareTo(Duration.ofSeconds(30)) < 0) {
            return false;
        }
        try {
            paymentSubscriptionService.reconcile(storeId);
            return true;
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.efi.reconcile_failed store_id={} type={}", storeId, ex.getClass().getSimpleName());
            return false;
        }
    }

    private boolean expirePendingCheckoutIfDue(Long storeId) {
        try {
            if (paymentSubscriptionService.find(storeId)
                    .filter(subscription -> subscription.getProvider() == PaymentProviderType.EFI_PIX).isPresent()) {
                return false;
            }
            return paymentSubscriptionService.expirePendingCheckout(storeId);
        } catch (RuntimeException ex) {
            LOGGER.warn("payments.pending_expiration_deferred store_id={} type={}",
                    storeId, ex.getClass().getSimpleName());
            return false;
        }
    }

    private String merchantError(RuntimeException exception) {
        return exception instanceof PaymentGatewayException
                ? paymentSubscriptionService.customerFacingError(exception.getMessage())
                : exception.getMessage();
    }

    static String formatBillingPrice(String currency, java.math.BigDecimal amount) {
        if ("BRL".equals(currency)) {
            return NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(amount);
        }
        if ("CLP".equals(currency) || "MXN".equals(currency)) {
            var formatter = NumberFormat.getNumberInstance(Locale.forLanguageTag("CLP".equals(currency) ? "es-CL" : "es-MX"));
            int digits = java.util.Currency.getInstance(currency).getDefaultFractionDigits();
            formatter.setMinimumFractionDigits(digits); formatter.setMaximumFractionDigits(digits);
            return currency + " " + formatter.format(amount);
        }
        return currency + " " + amount;
    }
}
