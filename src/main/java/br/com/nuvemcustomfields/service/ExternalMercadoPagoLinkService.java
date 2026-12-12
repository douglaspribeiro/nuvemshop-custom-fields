package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
public class ExternalMercadoPagoLinkService {
    public record Contract(String id, String account, PaymentEnvironment environment, PlanType plan,
                           BigDecimal amount, String currency, String status, String payment,
                           LocalDate paidFrom, LocalDate paidThrough) {}

    public record Audit(String evidence, String linkedBy, Instant linkedAt, String unlinkedBy, Instant unlinkedAt) {}

    public record Preview(long storeId, String storeName, PlanType currentPlan, Contract contract,
                          Audit audit, String conflict) {}

    // This fixture represents reviewed evidence for a demo store only. No adapter talks to Mercado Pago.
    public static final String DEMO_CONTRACT_ID = "nc41-demo-mp-contract";
    private static final Contract DEMO_CONTRACT = new Contract(DEMO_CONTRACT_ID, "Conta fictícia",
            PaymentEnvironment.SANDBOX, PlanType.PREMIUM, new BigDecimal("19.99"), "BRL", "Ativo — exemplo",
            "Aprovado — exemplo", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
    private static final String EVIDENCE = "NC41_DEMO_V1";

    public enum Result { LINKED, ALREADY_LINKED, UNLINKED, ALREADY_UNLINKED }

    public static class Conflict extends RuntimeException {
        public Conflict(String message) { super(message); }
    }

    private final StoreRepository stores;
    private final PaymentSubscriptionRepository subscriptions;
    private final JdbcTemplate db;

    public ExternalMercadoPagoLinkService(LocalHomologationGuard localGuard, StoreRepository stores,
                                         PaymentSubscriptionRepository subscriptions, JdbcTemplate db) {
        this.stores = stores;
        this.subscriptions = subscriptions;
        this.db = db;
    }

    @Transactional(readOnly = true)
    public Preview preview(long storeId, String contractId) {
        requireFixture(storeId, contractId);
        Store store = requireDemoStore(stores.findActiveByStoreId(storeId).orElse(null));
        return new Preview(storeId, store.getStoreName(), store.getEffectivePlan(), DEMO_CONTRACT,
                audit(storeId), competingContract(store));
    }

    @Transactional
    public Result link(long storeId, String contractId, String operator) {
        requireFixture(storeId, contractId);
        Store store = requireDemoStore(stores.findActiveByStoreIdForUpdate(storeId).orElse(null));
        Audit audit = audit(storeId);
        if (audit != null) {
            if (audit.unlinkedBy() == null) return Result.ALREADY_LINKED;
            throw new Conflict("O vínculo foi removido. O registro de auditoria foi preservado.");
        }
        String conflict = competingContract(store);
        if (conflict != null) throw new Conflict(conflict);
        db.update("""
                INSERT INTO nc41_external_mp_links (store_id, contract_id, evidence, linked_by, linked_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP(6))
                """, storeId, contractId, EVIDENCE, operator);
        return Result.LINKED;
    }

    @Transactional
    public Result unlink(long storeId, String contractId, String operator) {
        requireFixture(storeId, contractId);
        requireDemoStore(stores.findActiveByStoreIdForUpdate(storeId).orElse(null));
        Audit audit = audit(storeId);
        if (audit == null || audit.unlinkedBy() != null) return Result.ALREADY_UNLINKED;
        db.update("""
                UPDATE nc41_external_mp_links SET unlinked_by = ?, unlinked_at = CURRENT_TIMESTAMP(6)
                WHERE store_id = ? AND contract_id = ? AND unlinked_at IS NULL
                """, operator, storeId, contractId);
        return Result.UNLINKED;
    }

    private Audit audit(long storeId) {
        return db.query("""
                SELECT evidence, linked_by, linked_at, unlinked_by, unlinked_at
                FROM nc41_external_mp_links WHERE store_id = ? AND contract_id = ?
                """, (rs, row) -> {
                    var unlinkedAt = rs.getTimestamp("unlinked_at");
                    return new Audit(rs.getString("evidence"), rs.getString("linked_by"),
                            rs.getTimestamp("linked_at").toInstant(), rs.getString("unlinked_by"),
                            unlinkedAt == null ? null : unlinkedAt.toInstant());
                },
                storeId, DEMO_CONTRACT.id()).stream().findFirst().orElse(null);
    }

    private String competingContract(Store store) {
        if (store.getPixProvisionalUntil() != null && store.getPixProvisionalUntil().isAfter(Instant.now())) {
            return "A loja tem acesso Pix provisório. Confira a assinatura em andamento.";
        }
        if (subscriptions.findByStoreId(store.getStoreId())
                .filter(s -> s.isAccessActive() || s.getStatus() != PaymentSubscriptionStatus.CANCELED
                        || s.isCancellationPending()).isPresent()) {
            return "A loja tem outra assinatura ou tentativa que precisa de conferência.";
        }
        if (subscriptions.findByProviderSubscriptionId(DEMO_CONTRACT.id()).isPresent()
                || subscriptions.findByExternalReference(DEMO_CONTRACT.id()).isPresent()) {
            return "A referência já consta na cobrança. Confira a associação existente.";
        }
        return null;
    }

    private static void requireFixture(long storeId, String contractId) {
        if (storeId != LocalHomologationGuard.STORE_ID || !Objects.equals(contractId, DEMO_CONTRACT.id())) {
            throw new Conflict("Use a loja e o contrato fictícios da homologação local.");
        }
    }

    private static Store requireDemoStore(Store store) {
        if (store == null || !LocalHomologationGuard.STORE_TOKEN.equals(store.getAccessToken())) {
            throw new Conflict("A loja fictícia ainda não está disponível na homologação local.");
        }
        return store;
    }
}
