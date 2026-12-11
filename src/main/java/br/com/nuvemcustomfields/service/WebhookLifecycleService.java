package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.WebhookPayload;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class WebhookLifecycleService {
    @org.springframework.beans.factory.annotation.Autowired
    private BuyerUploadOrders buyerUploadOrders;

    private static final Logger LOGGER = LoggerFactory.getLogger(WebhookLifecycleService.class);

    @org.springframework.beans.factory.annotation.Autowired
    private OrderPersonalizationCatalog personalizationCatalog;

    private final StoreConfigurationHistoryService configurationHistory;
    private final OptionImageService images;
    private final StoreRepository storeRepository;
    private final PersonalizationRuleRepository ruleRepository;
    private final IntegrationLogService integrationLogService;
    private final NuvemshopBillingService billingService;
    private final PaymentSubscriptionService paymentSubscriptionService;
    private final StoreDepartureService departures;
    private final WinbackQueueService winback;

    public WebhookLifecycleService(
            StoreRepository storeRepository,
            PersonalizationRuleRepository ruleRepository,
            IntegrationLogService integrationLogService,
            NuvemshopBillingService billingService,
            PaymentSubscriptionService paymentSubscriptionService,
            StoreDepartureService departures,
            WinbackQueueService winback,
            OptionImageService images,
            StoreConfigurationHistoryService configurationHistory
    ) {
        this.configurationHistory = configurationHistory;
        this.images = images;
        this.storeRepository = storeRepository;
        this.ruleRepository = ruleRepository;
        this.integrationLogService = integrationLogService;
        this.billingService = billingService;
        this.paymentSubscriptionService = paymentSubscriptionService;
        this.departures = departures;
        this.winback = winback;
    }

    @Transactional
    public JsonNode handle(WebhookPayload payload) {
        if (payload == null || payload.event() == null) {
            return null;
        }
        switch (payload.event()) {
            case "order/created", "order/updated", "order/paid" -> {
                if (payload.storeId() != null && payload.id() != null) {
                    return buyerUploadOrders.order(payload.storeId(), payload.id());
                }
            }
            case "app/uninstalled" -> handleUninstalled(payload.storeId());
            case "product/deleted" -> handleProductDeleted(payload.storeId(), payload.id());
            case "subscription/updated" -> handleSubscriptionUpdated(payload.storeId());
            case "app/suspended" -> handleAppSuspended(payload.storeId());
            case "app/resumed" -> handleAppResumed(payload.storeId());
            default -> {
            }
        }
        return null;
    }

    private void handleUninstalled(Long storeId) {
        if (storeId == null) {
            LOGGER.warn("webhook.app_uninstalled.ignored reason=missing_store_id");
            return;
        }
        configurationHistory.captureDeparture(storeId, Instant.now());
        departures.record(storeId, false);
        paymentSubscriptionService.revokeAccessAfterUninstall(storeId);
        storeRepository.findByStoreId(storeId).ifPresent(store -> {
            if (store.getUninstalledAt() == null) store.setUninstalledAt(Instant.now());
            store.setAccessToken(null);
            store.setScope(null);
            store.setSubscriptionId(null);
            store.setPlan(PlanType.FREE);
            store.setManualPlanOverride(false);
            store.setBillingPlanExternalId(null);
            store.setBillingAmountCurrency(null);
            store.setBillingAmountValue(null);
            store.setBillingNextExecution(null);
            store.setBillingLastExecution(null);
            store.setBillingSuspended(false);
            store.setBillingLastSyncedAt(Instant.now());
            store.setBillingLastError(null);
            storeRepository.save(store);
            if (store.getAccessBlockedAt() == null) winback.enqueue(store);
            integrationLogService.info(
                    storeId,
                    "webhook.app_uninstalled",
                    "Loja desinstalada; acesso revogado e assinatura local limpa."
            );
        });
    }

    private void handleProductDeleted(Long storeId, Long productId) {
        if (storeId != null && productId != null) {
            images.lockStore(storeId);
            if (personalizationCatalog != null) ruleRepository.findWithFieldsByStoreIdAndProductId(storeId,productId)
                    .ifPresent(rule -> rule.getFields().forEach(personalizationCatalog::remember));
            images.deleteProduct(storeId, productId);
            ruleRepository.deleteByStoreIdAndProductId(storeId, productId);
            integrationLogService.info(storeId, "webhook.product_deleted", "Regras removidas para produto " + productId + ".");
        }
    }

    private void handleSubscriptionUpdated(Long storeId) {
        integrationLogService.info(storeId, "webhook.subscription_updated",
                "Evento de assinatura Nuvemshop ignorado; cobranca externa gerenciada pelo gateway configurado.");
    }

    private void handleAppSuspended(Long storeId) {
        billingService.markSuspended(storeId);
        integrationLogService.warn(storeId, "webhook.app_suspended", "App suspenso pela Nuvemshop; acesso premium bloqueado.");
    }

    private void handleAppResumed(Long storeId) {
        billingService.markResumed(storeId);
        integrationLogService.info(storeId, "webhook.app_resumed", "App retomado pela Nuvemshop; bloqueio da plataforma removido.");
    }
}
