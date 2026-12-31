package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.SupportTicketStatus;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.FeatureFlagRepository;
import br.com.nuvemcustomfields.repository.IntegrationLogRepository;
import br.com.nuvemcustomfields.repository.PlanEventRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.service.BackofficeService;
import br.com.nuvemcustomfields.service.StoreDepartureService;
import br.com.nuvemcustomfields.service.BackofficeSalesService;
import br.com.nuvemcustomfields.service.ScriptInstallService;
import br.com.nuvemcustomfields.service.SupportService;
import br.com.nuvemcustomfields.service.PaymentSubscriptionService;
import br.com.nuvemcustomfields.service.PaymentConfigurationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.math.BigDecimal;

@Controller
public class BackofficeController {
    @org.springframework.beans.factory.annotation.Autowired
    private br.com.nuvemcustomfields.service.BuyerFileStorage buyerFileStorageRouter;

    private static final Logger LOGGER = LoggerFactory.getLogger(BackofficeController.class);

    private final StoreRepository storeRepository;
    private final PlanEventRepository planEventRepository;
    private final FeatureFlagRepository featureFlagRepository;
    private final IntegrationLogRepository integrationLogRepository;
    private final BackofficeService backofficeService;
    private final br.com.nuvemcustomfields.service.NuvemshopApiClient apiClient;
    private final BackofficeSalesService backofficeSalesService;
    private final SupportService supportService;
    private final ScriptInstallService scriptInstallService;
    private final PaymentSubscriptionRepository paymentSubscriptionRepository;
    private final PaymentSubscriptionService paymentSubscriptionService;
    private final PaymentConfigurationService paymentConfigurationService;
    private final StoreDepartureService departures;
    private final br.com.nuvemcustomfields.repository.WinbackCampaignRepository winbackCampaigns;
    private final br.com.nuvemcustomfields.service.RenewalFailureEmailService renewalEmails;

    public BackofficeController(
            StoreRepository storeRepository,
            PlanEventRepository planEventRepository,
            FeatureFlagRepository featureFlagRepository,
            IntegrationLogRepository integrationLogRepository,
            BackofficeService backofficeService,
            BackofficeSalesService backofficeSalesService,
            SupportService supportService,
            ScriptInstallService scriptInstallService,
            PaymentSubscriptionRepository paymentSubscriptionRepository,
            PaymentSubscriptionService paymentSubscriptionService,
            PaymentConfigurationService paymentConfigurationService,
            StoreDepartureService departures,
            br.com.nuvemcustomfields.repository.WinbackCampaignRepository winbackCampaigns,
            br.com.nuvemcustomfields.service.RenewalFailureEmailService renewalEmails,
            br.com.nuvemcustomfields.service.NuvemshopApiClient apiClient
    ) {
        this.storeRepository = storeRepository;
        this.planEventRepository = planEventRepository;
        this.featureFlagRepository = featureFlagRepository;
        this.integrationLogRepository = integrationLogRepository;
        this.backofficeService = backofficeService;
        this.backofficeSalesService = backofficeSalesService;
        this.supportService = supportService;
        this.scriptInstallService = scriptInstallService;
        this.paymentSubscriptionRepository = paymentSubscriptionRepository;
        this.paymentSubscriptionService = paymentSubscriptionService;
        this.paymentConfigurationService = paymentConfigurationService;
        this.departures = departures;
        this.winbackCampaigns = winbackCampaigns;
        this.renewalEmails = renewalEmails;
        this.apiClient = apiClient;
    }

    @GetMapping("/backoffice")
    public String index(@RequestParam(required = false, defaultValue = "") String q,
                        @RequestParam(required = false, defaultValue = "") String plan,
                        @RequestParam(required = false, defaultValue = "") String status,
                        @RequestParam(required = false, defaultValue = "") String country, Model model) {
        LOGGER.debug("backoffice.index.open");
        var stores = storeRepository.findAll();
        populateStoreDirectory(model, stores, q, false, plan, status, country);
        long rules = backofficeService.fields();
        long flags = featureFlagRepository.count();
        model.addAttribute("rules", rules);
        model.addAttribute("flags", flags);
        model.addAttribute("sales", backofficeSalesService.summary());
        model.addAttribute("openTickets", supportService.openTickets());
        LOGGER.debug("backoffice.index.loaded stores={} rules={} flags={} open_tickets={}", stores.size(), rules, flags, supportService.openTickets());
        return "backoffice/index";
    }

    @GetMapping("/backoffice/sales")
    public String sales(@RequestParam(defaultValue = "1") int page, Model model) {
        model.addAttribute("sales", backofficeSalesService.summary());
        model.addAttribute("salesPage", backofficeSalesService.salesPage(page));
        return "backoffice/sales";
    }

    @GetMapping("/backoffice/stores")
    public String stores(@RequestParam(required = false, defaultValue = "") String q,
                         @RequestParam(required = false, defaultValue = "") String status, Model model, HttpSession session) {
        LOGGER.debug("backoffice.stores.open");
        var stores = storeRepository.findAll();
        boolean uninstalledOnly = "uninstalled".equals(status);
        populateStoreDirectory(model, stores, q, uninstalledOnly);
        model.addAttribute("uninstalledOnly", uninstalledOnly);
        model.addAttribute("departureActionToken", BackofficeStoreDepartureController.token(session));
        Map<Long, Store> byId = stores.stream().collect(Collectors.toMap(Store::getStoreId, Function.identity()));
        var reasons = stores.isEmpty() ? Map.of() : winbackCampaigns.findByStoreIdIn(byId.keySet()).stream()
                .filter(c -> c.getUninstalledAt().equals(byId.get(c.getStoreId()).getUninstalledAt()))
                .collect(Collectors.toMap(br.com.nuvemcustomfields.entity.WinbackCampaign::getStoreId, Function.identity()));
        model.addAttribute("departureCampaigns", reasons);
        LOGGER.debug("backoffice.stores.loaded stores_count={}", stores.size());
        return "backoffice/stores";
    }

    @GetMapping("/backoffice/stores/{storeId}")
    public String store(@PathVariable Long storeId, Model model, HttpSession session) {
        LOGGER.debug("backoffice.store.open store_id={}", storeId);
        var store = storeRepository.findByStoreId(storeId).orElseThrow();
        model.addAttribute("store", store);
        String storeUrl = null;
        try { storeUrl = apiClient.getStorePublicUrl(store); }
        catch (RuntimeException error) {
            LOGGER.warn("backoffice.store.url_unavailable store_id={} error_type={}", storeId, error.getClass().getSimpleName());
        }
        model.addAttribute("storeUrl", storeUrl);
        model.addAttribute("storeEmailToken", BackofficeStoreEmailController.token(session));
        model.addAttribute("departureActionToken", BackofficeStoreDepartureController.token(session));
        model.addAttribute("planTypes", PlanType.values());
        model.addAttribute("buyerStorageDefault", buyerFileStorageRouter.provider());
        model.addAttribute("buyerStorageEffective", buyerFileStorageRouter.forStore(storeId).provider());
        model.addAttribute("events", planEventRepository.findTop20ByStoreIdOrderByCreatedAtDesc(storeId));
        model.addAttribute("logs", integrationLogRepository.findTop20ByStoreIdOrderByCreatedAtDesc(storeId));
        var paymentSubscription = paymentSubscriptionRepository.findByStoreId(storeId).orElse(null);
        model.addAttribute("paymentSubscription", paymentSubscription);
        var renewalEmail = renewalEmails.preview(storeId);
        model.addAttribute("renewalEmail", renewalEmail);
        model.addAttribute("renewalAutomaticState", renewalEmails.automaticState(storeId));
        if (renewalEmail.eligible()) {
            model.addAttribute("renewalEmailToken",
                    BackofficeRenewalFailureEmailController.token(session, storeId, renewalEmail.fingerprint()));
            model.addAttribute("renewalWhatsAppMessage", renewalWhatsAppMessage(store.getStoreCountryCode()));
        }
        LOGGER.debug("backoffice.store.loaded store_id={}", storeId);
        return "backoffice/store";
    }

    private static String renewalWhatsAppMessage(String country) {
        boolean spanish = "es".equals(StoreLocale.forCountry(country).getLanguage());
        return spanish
                ? "¡Hola! Somos del equipo de Campos Personalizados. No pudimos confirmar el pago de la renovación de tu suscripción. Podés revisar el pago en Planes, dentro de la app. Si ya lo resolviste o necesitás ayuda, respondé por acá."
                : "Olá! Aqui é a equipe do Campos Personalizados. Não conseguimos confirmar o pagamento da renovação da sua assinatura. Você pode conferir a cobrança na seção Planos do app. Se já regularizou ou precisar de ajuda, responda por aqui.";
    }

    @PostMapping("/backoffice/stores/{storeId}/payment/reconcile")
    public String reconcilePayment(@PathVariable Long storeId, RedirectAttributes redirectAttributes) {
        try {
            paymentSubscriptionService.reconcile(storeId);
            redirectAttributes.addFlashAttribute("message", "Assinatura reconciliada com o gateway.");
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("error", "Falha ao reconciliar assinatura: " + ex.getMessage());
        }
        return "redirect:/backoffice/stores/{storeId}";
    }

    @PostMapping("/backoffice/stores/{storeId}/payment/cancel")
    public String cancelPayment(@PathVariable Long storeId, RedirectAttributes redirectAttributes) {
        try {
            paymentSubscriptionService.cancel(storeId);
            redirectAttributes.addFlashAttribute("message", "Cancelamento solicitado ao gateway. Confira o status da assinatura.");
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("error", "Falha ao cancelar assinatura: " + ex.getMessage());
        }
        return "redirect:/backoffice/stores/{storeId}";
    }

    @GetMapping("/backoffice/stores/{storeId}/scripts")
    public String scripts(@PathVariable Long storeId, Model model) {
        LOGGER.debug("backoffice.scripts.open store_id={}", storeId);
        var store = storeRepository.findByStoreId(storeId).orElseThrow();
        var diagnostics = scriptInstallService.diagnose(store);
        model.addAttribute("store", store);
        model.addAttribute("diagnostics", diagnostics);
        model.addAttribute("expectedSrcs", scriptInstallService.expectedScriptSrcs(store));
        LOGGER.debug(
                "backoffice.scripts.loaded store_id={} configured={} installed={} missing={}",
                storeId,
                diagnostics.configuredIds().size(),
                diagnostics.scripts().size(),
                diagnostics.missingIds()
        );
        return "backoffice/store-scripts";
    }

    @PostMapping("/backoffice/stores/{storeId}/scripts/reinstall")
    public String reinstallScripts(@PathVariable Long storeId, RedirectAttributes redirectAttributes) {
        LOGGER.info("backoffice.scripts.reinstall store_id={}", storeId);
        var store = storeRepository.findByStoreId(storeId).orElseThrow();
        try {
            scriptInstallService.installPersonalizerScript(store);
            redirectAttributes.addFlashAttribute("message", "Reinstalacao executada. Confira a tabela abaixo.");
        } catch (RuntimeException ex) {
            LOGGER.error("backoffice.scripts.reinstall.failed store_id={} message={}", storeId, ex.getMessage(), ex);
            redirectAttributes.addFlashAttribute("error", "Falha na reinstalacao: " + ex.getMessage());
        }
        return "redirect:/backoffice/stores/{storeId}/scripts";
    }

    @PostMapping("/backoffice/stores/{storeId}/plan")
    public String plan(@PathVariable Long storeId, @RequestParam PlanType plan, RedirectAttributes redirectAttributes) {
        LOGGER.info("backoffice.plan.override store_id={} plan={}", storeId, plan);
        backofficeService.overridePlan(storeId, plan);
        redirectAttributes.addFlashAttribute("message", "Plano atualizado.");
        return "redirect:/backoffice/stores/{storeId}";
    }

    @PostMapping("/backoffice/stores/{storeId}/courtesy-premium")
    public String courtesyPremium(
            @PathVariable Long storeId,
            @RequestParam(defaultValue = "false") boolean courtesyPremium,
            @RequestParam(required = false) String courtesyPremiumReason,
            RedirectAttributes redirectAttributes
    ) {
        LOGGER.info("backoffice.courtesy_premium.update store_id={} courtesy_premium={}", storeId, courtesyPremium);
        backofficeService.updateCourtesyPremium(storeId, courtesyPremium, courtesyPremiumReason);
        redirectAttributes.addFlashAttribute("message", courtesyPremium ? "Premium Cortesia ativado." : "Premium Cortesia removido.");
        return "redirect:/backoffice/stores/{storeId}";
    }

    @PostMapping("/backoffice/stores/{storeId}/premium-bonus")
    public String premiumBonus(
            @PathVariable Long storeId,
            @RequestParam PlanType plan,
            @RequestParam(defaultValue = "30") int days,
            RedirectAttributes redirectAttributes
    ) {
        try {
            boolean changedExistingBonus = backofficeService.grantOrChangePlanBonus(storeId, plan, days);
            redirectAttributes.addFlashAttribute(
                    "message",
                    changedExistingBonus
                            ? "Plano temporario alterado para " + plan.getDisplayName() + ". A data de termino foi mantida."
                            : plan.getDisplayName() + " concedido por " + days + " dias, sem cobranca ou renovacao automatica."
            );
        } catch (IllegalArgumentException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/backoffice/stores/{storeId}";
    }

    @PostMapping("/backoffice/stores/{storeId}/enter")
    public String enterStoreMode(@PathVariable Long storeId, HttpSession session, RedirectAttributes redirectAttributes) {
        LOGGER.info("backoffice.store_mode.enter store_id={}", storeId);
        var store = storeRepository.findActiveByStoreId(storeId);
        if (store.isEmpty()) {
            LOGGER.warn("backoffice.store_mode.enter.inactive_or_missing store_id={}", storeId);
            redirectAttributes.addFlashAttribute("error", "Loja ativa nao encontrada para entrar no modo loja.");
            return "redirect:/backoffice/stores/{storeId}";
        }
        BackofficeSessionInterceptor.enterStoreMode(session, storeId);
        redirectAttributes.addFlashAttribute("message", "Voce esta editando a loja pelo backoffice.");
        return "redirect:/admin";
    }

    @PostMapping("/backoffice/store-mode/exit")
    public String exitStoreMode(HttpSession session) {
        Object storeId = session.getAttribute(BackofficeSessionInterceptor.STORE_MODE_STORE_ID_SESSION_KEY);
        LOGGER.info("backoffice.store_mode.exit store_id={}", storeId);
        BackofficeSessionInterceptor.clearStoreMode(session, true);
        if (storeId instanceof Long id) {
            return "redirect:/backoffice/stores/" + id;
        }
        return "redirect:/backoffice/stores";
    }

    @GetMapping("/backoffice/flags")
    public String flags(Model model) {
        LOGGER.debug("backoffice.flags.open");
        var flags = featureFlagRepository.findAll();
        model.addAttribute("flags", flags);
        model.addAttribute("releaseFlags", java.util.Arrays.stream(
                GlobalReleaseFlags.Flag.values()).map(definition -> {
            var row = new br.com.nuvemcustomfields.entity.FeatureFlag();
            row.setKey(definition.key());
            row.setDescription(definition.description());
            row.setEnabled(flags.stream().anyMatch(saved -> definition.key().equals(saved.getKey()) && saved.isEnabled()));
            return row;
        }).toList());
        LOGGER.debug("backoffice.flags.loaded flags_count={}", flags.size());
        return "backoffice/flags";
    }

    @GetMapping("/backoffice/payments")
    public String payments(Model model) {
        var rules = paymentConfigurationService.rules();
        model.addAttribute("routingRules", rules);
        model.addAttribute("argentinaRouteMissing", rules.stream().noneMatch(rule -> "AR".equalsIgnoreCase(rule.getCountryCode())));
        model.addAttribute("catalogPrices", paymentConfigurationService.catalog());
        model.addAttribute("routingHistory", paymentConfigurationService.history());
        model.addAttribute("providers", java.util.Arrays.stream(PaymentProviderType.values())
                .filter(PaymentProviderType::isAvailable).toArray(PaymentProviderType[]::new));
        model.addAttribute("environments", PaymentEnvironment.values());
        model.addAttribute("paymentConfiguration", paymentConfigurationService);
        return "backoffice/payments";
    }

    @PostMapping("/backoffice/payments/routes")
    public String savePaymentRoute(@RequestParam String countryCode, @RequestParam PaymentProviderType provider,
            @RequestParam PaymentEnvironment environment, @RequestParam(defaultValue="false") boolean enabled,
            @RequestAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) Operator operator,
            RedirectAttributes redirectAttributes) {
        try {
            paymentConfigurationService.saveRoute(countryCode, provider, environment, enabled, operator.username());
            redirectAttributes.addFlashAttribute("message", "Rota de pagamento atualizada.");
        } catch (RuntimeException ex) { redirectAttributes.addFlashAttribute("error", ex.getMessage()); }
        return "redirect:/backoffice/payments";
    }

    @PostMapping("/backoffice/payments/catalog/{id}")
    public String savePaymentPrice(@PathVariable Long id, @RequestParam String currency,
            @RequestParam BigDecimal amount, @RequestParam(required=false) String providerPriceId,
            @RequestParam(defaultValue="false") boolean enabled, RedirectAttributes redirectAttributes) {
        try {
            var result=paymentConfigurationService.savePrice(id,currency,amount,providerPriceId,enabled);
            if (result.validated()) redirectAttributes.addFlashAttribute("message", result.message());
            else redirectAttributes.addFlashAttribute("error", "ID salvo, mas o preço não foi habilitado: "+result.message());
        } catch (RuntimeException ex) { redirectAttributes.addFlashAttribute("error", ex.getMessage()); }
        return "redirect:/backoffice/payments";
    }

    @PostMapping(value="/backoffice/payments/catalog/{id}", params="ajax")
    @ResponseBody
    public ResponseEntity<PaymentConfigurationService.PriceSaveResult> savePaymentPriceAjax(
            @PathVariable Long id, @RequestParam String currency, @RequestParam BigDecimal amount,
            @RequestParam(required=false) String providerPriceId, @RequestParam(defaultValue="false") boolean enabled) {
        try {
            return ResponseEntity.ok(paymentConfigurationService.savePrice(id,currency,amount,providerPriceId,enabled));
        } catch (RuntimeException ex) {
            String message=ex.getMessage()==null?"Não foi possível salvar o preço.":ex.getMessage();
            return ResponseEntity.unprocessableEntity()
                    .body(new PaymentConfigurationService.PriceSaveResult(false,false,message));
        }
    }

    @GetMapping("/backoffice/support")
    public String support(@RequestAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) Operator operator,
                          @RequestParam(required = false) SupportTicketStatus status,
                          @RequestParam(defaultValue = "") String q, Model model) {
        boolean readOnly = operator.role() == Role.SUPPORT;
        String query = q.strip().toLowerCase(Locale.ROOT);
        model.addAttribute("supportReadOnly", readOnly);
        model.addAttribute("query", q);
        model.addAttribute("selectedStatus", status);
        model.addAttribute("statuses", SupportTicketStatus.values());
        if (!readOnly) {
            var tickets = supportService.allTickets();
            var storeNames = supportService.storeNames(
                    tickets.stream().map(ticket -> ticket.getStoreId()).distinct().toList());
            model.addAttribute("storeNames", storeNames);
            model.addAttribute("tickets", tickets.stream()
                    .filter(ticket -> status == null || ticket.getStatus() == status)
                    .filter(ticket -> matchesSupportQuery(query, ticket.getId(), ticket.getStoreId(),
                            ticket.getSubject(), storeNames.get(ticket.getStoreId())))
                    .toList());
            model.addAttribute("openTickets", supportService.openTickets());
            return "backoffice/support";
        }
        var tickets = supportService.customFieldTickets();
        var storeNames = supportService.storeNames(
                tickets.stream().map(ticket -> ticket.storeId()).distinct().toList());
        model.addAttribute("storeNames", storeNames);
        model.addAttribute("openTickets", tickets.stream().filter(ticket -> ticket.status() == SupportTicketStatus.OPEN).count());
        model.addAttribute("tickets", tickets.stream()
                .filter(ticket -> status == null || ticket.status() == status)
                .filter(ticket -> matchesSupportQuery(query, ticket.id(), ticket.storeId(),
                        ticket.subject(), storeNames.get(ticket.storeId())))
                .toList());
        return "backoffice/support";
    }

    private static boolean matchesSupportQuery(String query, Long ticketId, Long storeId,
                                               String subject, String storeName) {
        return query.isEmpty()
                || subject.toLowerCase(Locale.ROOT).contains(query)
                || ticketId.toString().equals(query)
                || storeId.toString().equals(query)
                || (storeName != null && storeName.toLowerCase(Locale.ROOT).contains(query));
    }

    @GetMapping("/backoffice/support/{ticketId}")
    public String supportTicket(@PathVariable Long ticketId,
                                @RequestAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) Operator operator,
                                Model model) {
        boolean readOnly = operator.role() == Role.SUPPORT;
        model.addAttribute("supportReadOnly", readOnly);
        if (readOnly) {
            model.addAttribute("ticket", supportService.customFieldTicket(ticketId)
                    .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.NOT_FOUND)));
        } else {
            var ticket = supportService.requireTicket(ticketId);
            model.addAttribute("ticket", ticket);
            model.addAttribute("store", supportService.requireTicketStore(ticket));
            model.addAttribute("statuses", SupportTicketStatus.values());
        }
        model.addAttribute("messages", supportService.messages(ticketId));
        model.addAttribute("attachmentsByMessage", supportService.attachmentsByMessage(ticketId));
        return "backoffice/support-ticket";
    }

    @GetMapping("/backoffice/support/{ticketId}/attachments/{attachmentId}")
    public ResponseEntity<byte[]> downloadSupportAttachment(@PathVariable Long ticketId, @PathVariable Long attachmentId,
            @RequestAttribute(BackofficeSessionInterceptor.OPERATOR_ATTRIBUTE) Operator operator) {
        if (operator.role() == Role.SUPPORT && supportService.customFieldTicket(ticketId).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return supportService.attachment(ticketId, attachmentId)
                .map(SupportAttachmentWeb::download)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private void populateStoreDirectory(Model model, List<Store> allStores, String query) {
        populateStoreDirectory(model, allStores, query, false);
    }

    private void populateStoreDirectory(Model model, List<Store> allStores, String query, boolean uninstalledOnly) {
        populateStoreDirectory(model, allStores, query, uninstalledOnly, "", "", "");
    }

    private void populateStoreDirectory(Model model, List<Store> allStores, String query, boolean uninstalledOnly,
                                        String plan, String status, String country) {
        String normalizedQuery = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Comparator<Store> ordering = uninstalledOnly
                ? Comparator.comparing(Store::getUninstalledAt, Comparator.nullsLast(Comparator.reverseOrder()))
                : Comparator.comparing(Store::isActive).reversed()
                        .thenComparing(Store::getInstalledAt, Comparator.reverseOrder());
        List<Store> matching = allStores.stream()
                .filter(store -> !uninstalledOnly || !store.isActive())
                .filter(store -> normalizedQuery.isEmpty() || matches(store, normalizedQuery))
                .sorted(ordering)
                .toList();
        Map<Long, br.com.nuvemcustomfields.entity.PaymentSubscription> subscriptions = matching.isEmpty() ? Map.of()
                : paymentSubscriptionRepository.findByStoreIdIn(matching.stream()
                        .map(br.com.nuvemcustomfields.entity.Store::getStoreId).toList())
                .stream().collect(Collectors.toMap(br.com.nuvemcustomfields.entity.PaymentSubscription::getStoreId,
                        Function.identity()));
        List<Store> stores = matching.stream()
                .filter(store -> matchesPlan(store, plan))
                .filter(store -> matchesStatus(store, subscriptions.get(store.getStoreId()), status))
                .filter(store -> country == null || country.isBlank() || country.equalsIgnoreCase(store.getStoreCountryCode()))
                .toList();
        var active = allStores.stream().filter(br.com.nuvemcustomfields.entity.Store::isActive).toList();
        model.addAttribute("stores", stores);
        model.addAttribute("subscriptionsByStoreId", subscriptions);
        model.addAttribute("query", query == null ? "" : query.trim());
        model.addAttribute("selectedPlan", plan);
        model.addAttribute("selectedStatus", status);
        model.addAttribute("selectedCountry", country);
        model.addAttribute("countries", allStores.stream().map(Store::getStoreCountryCode)
                .filter(value -> value != null && !value.isBlank()).distinct().sorted().toList());
        model.addAttribute("installations", allStores.size());
        model.addAttribute("activeInstallations", active.size());
        model.addAttribute("inactiveInstallations", allStores.size() - active.size());
        model.addAttribute("departures", departures.summary());
        model.addAttribute("freeInstallations", active.stream().filter(store -> !store.isCourtesyPremium()
                && (store.getEffectivePlan() == PlanType.FREE || store.getEffectivePlan() == PlanType.FREE_GRATIS)).count());
        model.addAttribute("courtesyInstallations", active.stream().filter(br.com.nuvemcustomfields.entity.Store::isCourtesyPremium).count());
        model.addAttribute("essentialInstallations", active.stream().filter(store -> !store.isCourtesyPremium()
                && store.getEffectivePlan() == PlanType.PREMIUM).count());
        model.addAttribute("proInstallations", active.stream().filter(store -> !store.isCourtesyPremium()
                && store.getEffectivePlan() == PlanType.PREMIUM_PLUS).count());
        model.addAttribute("ultraInstallations", active.stream().filter(store -> !store.isCourtesyPremium()
                && store.getEffectivePlan() == PlanType.PREMIUM_ULTRA).count());
    }

    private static boolean matchesPlan(Store store, String plan) {
        if (plan == null || plan.isBlank()) return true;
        if ("COURTESY".equals(plan)) return store.isCourtesyPremium();
        if (store.isCourtesyPremium()) return false;
        return switch (plan) {
            case "FREE" -> store.getEffectivePlan() == PlanType.FREE || store.getEffectivePlan() == PlanType.FREE_GRATIS;
            case "PREMIUM" -> store.getEffectivePlan() == PlanType.PREMIUM;
            case "PREMIUM_PLUS" -> store.getEffectivePlan() == PlanType.PREMIUM_PLUS;
            case "PREMIUM_ULTRA" -> store.getEffectivePlan() == PlanType.PREMIUM_ULTRA;
            default -> false;
        };
    }

    private static boolean matchesStatus(Store store, br.com.nuvemcustomfields.entity.PaymentSubscription subscription, String status) {
        if (status == null || status.isBlank()) return true;
        return switch (status) {
            case "INSTALLED" -> store.isActive();
            case "UNINSTALLED" -> store.getUninstalledAt() != null;
            case "ERASURE_PENDING" -> store.isErasurePending();
            case "BLOCKED" -> store.getAccessBlockedAt() != null;
            case "NO_SUBSCRIPTION" -> subscription == null;
            default -> subscription != null && subscription.getStatus().name().equals(status);
        };
    }

    private static boolean matches(br.com.nuvemcustomfields.entity.Store store, String query) {
        return Long.toString(store.getStoreId()).contains(query)
                || (store.getStoreName() != null && store.getStoreName().toLowerCase(Locale.ROOT).contains(query))
                || (store.getStoreCountryCode() != null && store.getStoreCountryCode().toLowerCase(Locale.ROOT).contains(query));
    }

    @PostMapping("/backoffice/support/{ticketId}/messages")
    public String replySupport(
            @PathVariable Long ticketId,
            @RequestParam String message,
            @RequestParam(name = "attachments", required = false) List<MultipartFile> attachments,
            RedirectAttributes redirectAttributes
    ) {
        try {
            supportService.replyFromSupport(ticketId, message, SupportAttachmentWeb.supportImages(attachments));
            redirectAttributes.addFlashAttribute("message", "Resposta registrada.");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        } catch (IOException ex) {
            redirectAttributes.addFlashAttribute("error", "Não foi possível ler as imagens anexadas.");
        }
        return "redirect:/backoffice/support/" + ticketId;
    }

    @PostMapping("/backoffice/support/{ticketId}/status")
    public String supportStatus(
            @PathVariable Long ticketId,
            @RequestParam SupportTicketStatus status,
            RedirectAttributes redirectAttributes
    ) {
        supportService.updateStatus(ticketId, status);
        redirectAttributes.addFlashAttribute("message", status == SupportTicketStatus.CLOSED ? "Chamado encerrado." : "Chamado reaberto.");
        return "redirect:/backoffice/support/" + ticketId;
    }

    @PostMapping("/backoffice/flags")
    public String saveFlag(@RequestParam String key, @RequestParam(defaultValue = "false") boolean enabled,
                           @RequestParam(required = false) String description, HttpServletRequest request) {
        try {
            String savedKey = backofficeService.saveFlag(key, enabled, description);
            BackofficeSessionInterceptor.usePersistedFlagTarget(request, savedKey, enabled);
        } catch (IllegalArgumentException ex) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Chave da flag inválida.", ex);
        }
        return "redirect:/backoffice/flags";
    }
}
