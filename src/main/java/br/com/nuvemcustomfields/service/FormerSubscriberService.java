package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FormerSubscriberService {
    private static final Set<String> PAID_SOURCES = Set.of("BILLING", "EFI_CHECKOUT", "PAYMENT_RECONCILE",
            "PAYMENT_WEBHOOK", "PAYMENT_UPGRADE", "STRIPE_CHECKOUT", "CREEM_CHECKOUT", "PENDING_TIMEOUT_RECONCILE");

    private final StoreRepository stores;
    private final PaymentSubscriptionRepository subscriptions;
    private final PlanEventRepository events;
    private final PaymentNotificationOutboxRepository payments;

    public FormerSubscriberService(StoreRepository stores, PaymentSubscriptionRepository subscriptions,
            PlanEventRepository events, PaymentNotificationOutboxRepository payments) {
        this.stores = stores;
        this.subscriptions = subscriptions;
        this.events = events;
        this.payments = payments;
    }

    public record Row(Long id, String name, String country, String plan, PaymentProviderType provider,
                      PaymentSubscriptionStatus status, String situation, Instant start, Instant expired, Instant failure,
                      Instant grace, String reason, String message) {
        public int priority() {
            if (message == null) return 3;
            if ("PAST_DUE".equals(situation)) return 0;
            return "ERROR".equals(situation) ? 1 : 2;
        }

        public Instant overdueSince() {
            return failure != null ? failure : expired;
        }
    }

    @Transactional(readOnly = true)
    public List<Row> list() {
        var all = stores.findAll();
        if (all.isEmpty()) return List.of();
        var ids = all.stream().map(Store::getStoreId).toList();
        var contracts = subscriptions.findByStoreIdIn(ids).stream()
                .collect(Collectors.toMap(PaymentSubscription::getStoreId, Function.identity()));
        var history = events.findByStoreIdInOrderByCreatedAtAscIdAsc(ids).stream()
                .collect(Collectors.groupingBy(PlanEvent::getStoreId));
        var paid = payments.findPaidStoreIds();
        var rows = new ArrayList<Row>();
        Instant now = Instant.now();
        for (Store store : all) {
            Long id = store.getStoreId();
            Row row = classify(store, contracts.get(id), history.getOrDefault(id, List.of()), paid.contains(id), now);
            if (row != null) rows.add(row);
        }
        rows.sort(Comparator.comparingInt(Row::priority)
                .thenComparing(Row::overdueSince, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Row::id));
        return rows;
    }

    static Row classify(Store store, PaymentSubscription sub, List<PlanEvent> events, boolean paid, Instant now) {
        if (sub != null && (sub.getProviderEnvironment() != PaymentEnvironment.PRODUCTION
                || sub.getProvider() == PaymentProviderType.DODO_TEST || sub.getStatus() == PaymentSubscriptionStatus.ACTIVE))
            return null;
        if (sub != null && !sub.isCancellationByBackoffice()
                && (sub.getCancellationRequestedAt() != null || sub.isCancellationPending())) return null;
        Instant failure = sub == null ? null : sub.getRenewalFailureDetectedAt();
        Instant contractStart = sub == null ? null : sub.getPaidStartedAt();
        paid = paid || contractStart != null || failure != null;
        Instant start = null;
        Instant expired = null;
        PlanType plan = null;
        for (var event : events) {
            if (event.getToPlan().isBillable() && PAID_SOURCES.contains(event.getSource())) {
                if (event.getFromPlan() == null || !event.getFromPlan().isBillable())
                    start = event.getCreatedAt();
                expired = null;
                plan = event.getToPlan();
                paid = true;
            } else if (paid && expired == null && (contractStart == null || !event.getCreatedAt().isBefore(contractStart))
                    && (failure == null || !event.getCreatedAt().isBefore(failure)) && event.getFromPlan() != null
                    && event.getFromPlan().isBillable() && !event.getToPlan().isBillable()) {
                expired = event.getCreatedAt();
            }
        }

        if (contractStart != null) start = contractStart;
        var status = sub == null ? null : sub.getStatus();
        boolean error = status == PaymentSubscriptionStatus.ERROR || (status == PaymentSubscriptionStatus.PENDING
                && (hasText(sub.getLastError()) || hasText(sub.getTechnicalError()) || RenewalFailurePolicy.recordedFailure(sub)));
        boolean overdue = status == PaymentSubscriptionStatus.PAST_DUE;
        boolean problem = overdue || error || status == PaymentSubscriptionStatus.PAUSED;
        boolean access = store.getEffectivePlan().isBillable() || (sub != null && sub.isAccessActive());
        if (access && !problem) return null;
        Instant grace = sub != null && sub.getGraceUntil() != null && now.isBefore(sub.getGraceUntil())
                ? sub.getGraceUntil() : null;
        if (access || grace != null) {
            expired = null;
        } else if (sub != null && expired == null && paid) {
            Instant end = sub.getCancellationEffectiveAt();
            if (end == null) end = sub.getCurrentPeriodEnd();
            if (end != null && !end.isAfter(now) && (start == null || !end.isBefore(start))) expired = end;
        }
        boolean ended = paid && !access && grace == null && (expired != null
                || status == PaymentSubscriptionStatus.CANCELED || status == PaymentSubscriptionStatus.PAUSED
                || (sub != null && "expired".equalsIgnoreCase(sub.getProviderStatus())));
        if (!overdue && !error && !ended) return null;
        String situation = overdue ? "PAST_DUE" : error ? "ERROR" : "EXPIRED";
        if (sub != null && sub.getPlan() != null && (plan == null || sub.getPaidStartedAt() != null))
            plan = sub.getPlan();
        String reason;
        if (!paid || status == PaymentSubscriptionStatus.PENDING) reason = "Verificar cobrança";
        else if (!store.isActive()) reason = "Loja sem acesso ao app";
        else if (store.isManualPlanOverride() || store.isCourtesyPremium()) reason = "Plano manual ou cortesia";
        else if (grace != null) reason = "Em tolerância";
        else if (access) reason = "Acesso ainda ativo";
        else if (sub == null) reason = "Sem contrato atual";
        else if (status == PaymentSubscriptionStatus.CANCELED || sub.isCancellationPending()
                || sub.getCancellationRequestedAt() != null || sub.getCancellationEffectiveAt() != null)
            reason = "Cancelamento";
        else if (sub.isUpgradePaymentPending() || sub.getUpgradePlan() != null) reason = "Upgrade pendente";
        else if (!problem || (sub.getProvider() == PaymentProviderType.EFI && status != PaymentSubscriptionStatus.ERROR)
                || sub.getPlan() == null || !sub.getPlan().isBillable()
                || !hasText(sub.getProviderSubscriptionId()) || !hasText(sub.getLastPaymentId())
                || !RenewalFailurePolicy.recordedFailure(sub)) reason = "Verificar cobrança";
        else reason = null;

        return new Row(store.getStoreId(), store.getStoreName(), store.getStoreCountryCode(),
                plan == null ? null : plan.getDisplayName(), sub == null ? null : sub.getProvider(),
                status, situation, start, expired, failure, grace, reason, reason == null ? message(store) : null);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String message(Store store) {
        return "es".equals(StoreLocale.forCountry(store.getStoreCountryCode()).getLanguage())
                ? "¡Hola! Somos del equipo de Campos Personalizados. No pudimos confirmar el pago de tu renovación y las configuraciones que dependen del plan pago están en pausa. Para reactivarlas, abrí la app y revisá el pago en Planes. Si ya pagaste o necesitás ayuda, respondé por acá."
                : "Olá! Aqui é a equipe do Campos Personalizados. Não conseguimos confirmar o pagamento da renovação e as configurações que dependem do plano pago estão pausadas. Para reativá-las, abra o app e confira o pagamento em Planos. Se já pagou ou precisar de ajuda, responda por aqui.";
    }
}
