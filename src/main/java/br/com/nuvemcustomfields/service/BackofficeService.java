package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.FeatureFlag;
import br.com.nuvemcustomfields.entity.PlanEvent;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.FeatureFlagRepository;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.PersonalizationRuleRepository;
import br.com.nuvemcustomfields.repository.PlanEventRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BackofficeService {

    private final StoreRepository storeRepository;
    private final PersonalizationRuleRepository ruleRepository;
    private final PersonalizationFieldRepository fieldRepository;
    private final PlanEventRepository planEventRepository;
    private final FeatureFlagRepository featureFlagRepository;

    public BackofficeService(
            StoreRepository storeRepository,
            PersonalizationRuleRepository ruleRepository,
            PersonalizationFieldRepository fieldRepository,
            PlanEventRepository planEventRepository,
            FeatureFlagRepository featureFlagRepository
    ) {
        this.storeRepository = storeRepository;
        this.ruleRepository = ruleRepository;
        this.fieldRepository = fieldRepository;
        this.planEventRepository = planEventRepository;
        this.featureFlagRepository = featureFlagRepository;
    }

    public long activeStores() {
        return storeRepository.findAll().stream().filter(Store::isActive).count();
    }

    public long fields() {
        return ruleRepository.findAll().stream().mapToLong(rule -> fieldRepository.countByRuleId(rule.getId())).sum();
    }

    @Transactional
    public void overridePlan(Long storeId, PlanType toPlan) {
        Store store = storeRepository.findByStoreIdForUpdate(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Loja nao encontrada."));
        PlanType fromPlan = store.getEffectivePlan();
        if (store.isPremiumBonusActive()) {
            store.setPremiumBonusExpiresAt(java.time.Instant.now());
        }
        store.setPlan(toPlan);
        store.setManualPlanOverride(toPlan.isBillable());
        store.setBillingSuspended(false);
        storeRepository.save(store);

        PlanEvent event = new PlanEvent();
        event.setStoreId(storeId);
        event.setFromPlan(fromPlan);
        event.setToPlan(toPlan);
        event.setSource("OVERRIDE");
        planEventRepository.save(event);
    }

    @Transactional
    public void updateCourtesyPremium(Long storeId, boolean courtesyPremium, String reason) {
        Store store = storeRepository.findByStoreId(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Loja nao encontrada."));
        store.setCourtesyPremium(courtesyPremium);
        store.setCourtesyPremiumReason(normalizeReason(courtesyPremium, reason));
        storeRepository.save(store);
    }

    private String normalizeReason(boolean courtesyPremium, String reason) {
        if (!courtesyPremium || reason == null || reason.isBlank()) {
            return null;
        }
        return reason.strip();
    }

    @Transactional
    public boolean grantOrChangePlanBonus(Long storeId, PlanType bonusPlan) {
        return grantOrChangePlanBonus(storeId, bonusPlan, 30);
    }

    @Transactional
    public boolean grantOrChangePlanBonus(Long storeId, PlanType bonusPlan, int days) {
        if (days != 7 && days != 30) {
            throw new IllegalArgumentException("Selecione 7 ou 30 dias para a cortesia.");
        }
        if (bonusPlan != PlanType.PREMIUM && bonusPlan != PlanType.PREMIUM_PLUS) {
            throw new IllegalArgumentException("Selecione o plano Essencial ou Pro para a cortesia.");
        }
        Store store = storeRepository.findByStoreId(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Loja nao encontrada."));
        boolean changingActiveBonus = store.isPremiumBonusActive();
        if (!store.isActive() || store.getPlan().isBillable() || store.getSubscriptionId() != null
                || (store.isCourtesyPremium() && !changingActiveBonus)) {
            throw new IllegalArgumentException("Cortesia temporaria disponivel apenas para loja ativa no plano gratuito, sem assinatura ou cortesia ativa.");
        }
        PlanType previousPlan = store.getEffectivePlan();
        if (changingActiveBonus && previousPlan == bonusPlan) {
            throw new IllegalArgumentException("A loja ja esta usando esse plano temporario.");
        }
        if (!changingActiveBonus) {
            java.time.Instant now = java.time.Instant.now();
            store.setPremiumBonusStartedAt(now);
            store.setPremiumBonusExpiresAt(now.plus(days, java.time.temporal.ChronoUnit.DAYS));
        }
        store.setPremiumBonusPlan(bonusPlan);
        storeRepository.save(store);

        PlanEvent event = new PlanEvent();
        event.setStoreId(storeId);
        event.setFromPlan(previousPlan);
        event.setToPlan(bonusPlan);
        event.setSource(changingActiveBonus ? "BONUS_PLAN_CHANGE" : "BONUS_" + days + "_DAYS");
        planEventRepository.save(event);
        return changingActiveBonus;
    }

    @Transactional
    public String saveFlag(String key, boolean enabled, String description) {
        String submittedKey = FeatureFlag.canonicalKey(key);
        if (submittedKey == null) throw new IllegalArgumentException("Chave da flag inválida.");
        var release = java.util.Arrays.stream(GlobalReleaseFlags.Flag.values())
                .filter(flag -> flag.key().equalsIgnoreCase(submittedKey)).findFirst();
        String canonicalKey = release.map(GlobalReleaseFlags.Flag::key).orElse(submittedKey);
        FeatureFlag flag = featureFlagRepository.findById(canonicalKey).orElseGet(() -> {
            var created = new FeatureFlag();
            created.setKey(canonicalKey);
            return created;
        });
        flag.setEnabled(enabled);
        flag.setDescription(release.map(GlobalReleaseFlags.Flag::description)
                .orElseGet(() -> description == null || description.isBlank() ? null : description.strip()));
        return featureFlagRepository.save(flag).getKey();
    }
}
