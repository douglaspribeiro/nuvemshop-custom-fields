package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ExternalMercadoPagoLinkServiceTest {
    private static final long STORE_ID = LocalHomologationGuard.STORE_ID;
    private static final String CONTRACT = ExternalMercadoPagoLinkService.DEMO_CONTRACT_ID;
    private final StoreRepository stores = mock(StoreRepository.class);
    private final PaymentSubscriptionRepository subscriptions = mock(PaymentSubscriptionRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final Store store = new Store();
    private final ExternalMercadoPagoLinkService links = new ExternalMercadoPagoLinkService(
            mock(LocalHomologationGuard.class), stores, subscriptions, db);

    @BeforeEach
    void prepareFixture() {
        store.setStoreId(STORE_ID);
        store.setStoreName("Loja fictícia");
        store.setAccessToken(LocalHomologationGuard.STORE_TOKEN);
        store.setPlan(PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);
        when(stores.findActiveByStoreId(STORE_ID)).thenReturn(Optional.of(store));
        when(stores.findActiveByStoreIdForUpdate(STORE_ID)).thenReturn(Optional.of(store));
    }

    @Test
    void previewDoesNotWriteAndSeparatesContractFromCurrentPlan() {
        var preview = links.preview(STORE_ID, CONTRACT);
        assertThat(preview.currentPlan()).isEqualTo(PlanType.PREMIUM_PLUS);
        assertThat(preview.contract().plan()).isEqualTo(PlanType.PREMIUM);
        assertThat(preview.contract().account()).isEqualTo("Conta fictícia");
        assertThat(preview.audit()).isNull();
        assertThat(preview.conflict()).isNull();
        verify(db, never()).update(anyString(), any(Object[].class));
        verify(stores, never()).findActiveByStoreIdForUpdate(anyLong());
    }

    @Test
    void cannotUseAnotherStoreOrContractOrAMismatchedFixtureToken() {
        assertThatThrownBy(() -> links.link(12, CONTRACT, "operador"))
                .isInstanceOf(ExternalMercadoPagoLinkService.Conflict.class);
        assertThatThrownBy(() -> links.link(STORE_ID, "contrato-externo", "operador"))
                .isInstanceOf(ExternalMercadoPagoLinkService.Conflict.class);
        verifyNoInteractions(stores, subscriptions, db);
        store.setAccessToken("other-fixture-token");
        assertThatThrownBy(() -> links.link(STORE_ID, CONTRACT, "operador"))
                .isInstanceOf(ExternalMercadoPagoLinkService.Conflict.class);
        verifyNoInteractions(db, subscriptions);
    }

    @Test
    void linkLocksStoreThenAuditsOnceAndKeepsExistingAccess() {
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<ExternalMercadoPagoLinkService.Audit>>any(),
                eq(STORE_ID), eq(CONTRACT))).thenReturn(List.of(), List.of(activeAudit()));

        assertThat(links.link(STORE_ID, CONTRACT, "operador")).isEqualTo(ExternalMercadoPagoLinkService.Result.LINKED);
        assertThat(links.link(STORE_ID, CONTRACT, "outro-operador")).isEqualTo(ExternalMercadoPagoLinkService.Result.ALREADY_LINKED);

        var order = inOrder(stores, db);
        order.verify(stores).findActiveByStoreIdForUpdate(STORE_ID);
        order.verify(db).query(anyString(), ArgumentMatchers.<RowMapper<ExternalMercadoPagoLinkService.Audit>>any(),
                eq(STORE_ID), eq(CONTRACT));
        order.verify(db).update(contains("INSERT INTO nc41_external_mp_links"), eq(STORE_ID), eq(CONTRACT),
                eq("NC41_DEMO_V1"), eq("operador"));
        verify(db, times(1)).update(contains("INSERT INTO"), any(Object[].class));
        verify(stores, never()).save(any());
        verify(subscriptions, never()).save(any());
        assertThat(store.isManualPlanOverride()).isTrue();
        assertThat(store.getEffectivePlan()).isEqualTo(PlanType.PREMIUM_PLUS);
    }

    @Test
    void competingCheckoutOrReferenceCannotBeLinked() {
        var competing = new PaymentSubscription();
        competing.setStatus(PaymentSubscriptionStatus.PENDING);
        when(subscriptions.findByStoreId(STORE_ID)).thenReturn(Optional.of(competing), Optional.empty());
        when(subscriptions.findByProviderSubscriptionId(CONTRACT)).thenReturn(Optional.of(competing));

        assertThatThrownBy(() -> links.link(STORE_ID, CONTRACT, "operador"))
                .isInstanceOf(ExternalMercadoPagoLinkService.Conflict.class).hasMessageContaining("outra assinatura");
        assertThatThrownBy(() -> links.link(STORE_ID, CONTRACT, "operador"))
                .isInstanceOf(ExternalMercadoPagoLinkService.Conflict.class).hasMessageContaining("referência já consta");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void unlinkIsIdempotentAndPreservesAudit() {
        var previous = activeAudit();
        var removed = new ExternalMercadoPagoLinkService.Audit(previous.evidence(), previous.linkedBy(),
                previous.linkedAt(), "operador", Instant.parse("2026-11-30T07:01:00Z"));
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<ExternalMercadoPagoLinkService.Audit>>any(),
                eq(STORE_ID), eq(CONTRACT))).thenReturn(List.of(previous), List.of(removed));

        assertThat(links.unlink(STORE_ID, CONTRACT, "operador")).isEqualTo(ExternalMercadoPagoLinkService.Result.UNLINKED);
        assertThat(links.unlink(STORE_ID, CONTRACT, "operador")).isEqualTo(ExternalMercadoPagoLinkService.Result.ALREADY_UNLINKED);
        assertThatThrownBy(() -> links.link(STORE_ID, CONTRACT, "operador"))
                .isInstanceOf(ExternalMercadoPagoLinkService.Conflict.class).hasMessageContaining("auditoria");
        verify(db).update(contains("UPDATE nc41_external_mp_links"), eq("operador"), eq(STORE_ID), eq(CONTRACT));
        verifyNoInteractions(subscriptions);
        assertThat(store.getEffectivePlan()).isEqualTo(PlanType.PREMIUM_PLUS);
    }

    private static ExternalMercadoPagoLinkService.Audit activeAudit() {
        return new ExternalMercadoPagoLinkService.Audit("NC41_DEMO_V1", "operador",
                Instant.parse("2026-11-30T07:00:00Z"), null, null);
    }
}
