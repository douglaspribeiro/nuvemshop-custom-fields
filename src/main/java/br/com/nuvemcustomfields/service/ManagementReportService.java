package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.ManagementReport;
import br.com.nuvemcustomfields.dto.SubscriptionReportRow;
import br.com.nuvemcustomfields.entity.*;
import br.com.nuvemcustomfields.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ManagementReportService {
    private final StoreRepository stores;
    private final PersonalizationRuleRepository rules;
    private final PersonalizationFieldRepository fields;
    private final PlanEventRepository events;
    private final PaymentSubscriptionRepository subscriptions;
    private final Clock clock;

    @Autowired
    public ManagementReportService(StoreRepository stores, PersonalizationRuleRepository rules,
            PersonalizationFieldRepository fields, PlanEventRepository events,
            PaymentSubscriptionRepository subscriptions) {
        this(stores, rules, fields, events, subscriptions, Clock.system(ZoneId.of("America/Sao_Paulo")));
    }

    ManagementReportService(StoreRepository stores, PersonalizationRuleRepository rules,
            PersonalizationFieldRepository fields, PlanEventRepository events,
            PaymentSubscriptionRepository subscriptions, Clock clock) {
        this.stores = stores; this.rules = rules; this.fields = fields; this.events = events;
        this.subscriptions = subscriptions; this.clock = clock;
    }

    public ManagementReport report() {
        var all = stores.findAll();
        var ids = all.stream().map(Store::getStoreId).filter(Objects::nonNull).toList();
        var byStore = ids.isEmpty() ? Map.<Long, PaymentSubscription>of() : subscriptions.findByStoreIdIn(ids).stream()
                .collect(Collectors.toMap(PaymentSubscription::getStoreId, Function.identity()));
        var mrr = new TreeMap<String, BigDecimal>();
        var projected = new TreeMap<String, BigDecimal>();
        var projectedCounts = new TreeMap<String, Long>();
        LocalDate today = LocalDate.now(clock);
        YearMonth month = YearMonth.from(today);
        var rows = new ArrayList<SubscriptionReportRow>();
        for (Store store : all) {
            PaymentSubscription current = store.getStoreId() == null ? null : byStore.get(store.getStoreId());
            BigDecimal monthlyAmount = recurringAmount(store, current);
            String exclusion = exclusionReason(store, current, monthlyAmount);
            var row = SubscriptionReportRow.from(store, current, exclusion, monthlyAmount, clock.getZone());
            rows.add(row);
            if (exclusion != null) continue;
            BigDecimal nextAmount = current == null ? monthlyAmount : current.getAmountValue();
            String currency = row.currency().strip().toUpperCase(Locale.ROOT);
            LocalDate next = row.nextPaymentDate();
            mrr.merge(currency, monthlyAmount, BigDecimal::add);
            if (next != null && !next.isBefore(today) && YearMonth.from(next).equals(month) && nextAmount != null) {
                projected.merge(currency, nextAmount, BigDecimal::add);
                projectedCounts.merge(currency, 1L, Long::sum);
            }
        }
        long fieldCount = fields.count();
        return new ManagementReport(
                all.stream().filter(s -> !s.getPlan().isBillable()).count(),
                all.stream().filter(s -> s.getPlan() == PlanType.PREMIUM).count(),
                all.stream().filter(s -> s.getPlan() == PlanType.PREMIUM_PLUS).count(),
                all.stream().filter(s -> s.getPlan() == PlanType.PREMIUM_ULTRA).count(),
                mrr.getOrDefault("BRL", BigDecimal.ZERO), events.count(), rules.count(), fieldCount,
                month, Map.copyOf(mrr), Map.copyOf(projected), Map.copyOf(projectedCounts),
                rows.stream().sorted(Comparator.comparing(SubscriptionReportRow::name).thenComparing(r -> String.valueOf(r.id()))).toList(),
                clock.instant());
    }
    private static BigDecimal recurringAmount(Store store, PaymentSubscription subscription) {
        if (subscription == null) return store.getBillingAmountValue();
        return subscription.isWinbackRestorePending() && subscription.getWinbackRegularAmount() != null
                ? subscription.getWinbackRegularAmount() : subscription.getAmountValue();
    }

    private static String exclusionReason(Store store, PaymentSubscription subscription, BigDecimal amount) {
        if (!store.isActive()) return "Loja inativa";
        if (store.isCourtesyPremium()) return "Cortesia";
        if (store.isBillingSuspended()) return "Cobrança suspensa";
        if (!store.getPlan().isBillable()) return "Plano gratuito";
        String currency;
        if (subscription != null) {
            if (subscription.getProviderEnvironment() != PaymentEnvironment.PRODUCTION) return "Ambiente de teste ou não informado";
            if (subscription.isCancellationPending()) return "Cancelamento solicitado";
            if (subscription.getStatus() != PaymentSubscriptionStatus.ACTIVE) return "Assinatura não ativa";
            if (!subscription.isAccessActive()) return "Acesso da assinatura inativo";
            currency = subscription.getCurrency();
        } else {
            if (store.getSubscriptionId() == null || store.getSubscriptionId().isBlank()) return "Sem contrato registrado";
            currency = store.getBillingAmountCurrency();
        }
        if (amount == null) return "Valor contratual não informado";
        if (currency == null || currency.isBlank()) return "Moeda contratual não informada";
        return null;
    }
}
