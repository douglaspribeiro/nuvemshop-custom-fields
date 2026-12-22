package br.com.nuvemcustomfields.cashback;

import static br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.cashback.CashbackCouponReservations.Key;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Kind;
import br.com.nuvemcustomfields.cashback.CashbackPlatform.Shop;
import br.com.nuvemcustomfields.cashback.CashbackRedemptionSettlement.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CashbackRedemptionSettlementTest {
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final Shop SHOP = new Shop(Kind.NUVEMSHOP, "721", "991");
    private static final Key KEY = new Key(SHOP, 7, UUID.randomUUID());
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final Platform platform = mock(Platform.class);
    private final Store store = mock(Store.class);
    private final CashbackRedemptionSettlement service =
            new CashbackRedemptionSettlement(true, clock, Map.of(Kind.NUVEMSHOP, platform));

    @Test
    void holdsWhilePaymentIsPendingAndIgnoresClosureProofForAnotherShop() {
        when(platform.supports(SHOP)).thenReturn(true);
        var differentShop = new Shop(Kind.NUVEMSHOP, "721", "998");
        when(platform.observe(KEY)).thenReturn(new Pending(), new Closed(new Key(differentShop, 7, KEY.request()), null));
        assertThat(service.reconcile(KEY)).isEqualTo(PENDING);
        assertThat(service.reconcile(KEY)).isEqualTo(REVIEW);
        verifyNoInteractions(store);
    }

    @Test
    void expiredSweepKeepsOriginalGenerationUntilDefinitiveClosure() {
        when(platform.supports(SHOP)).thenReturn(true);
        when(platform.store()).thenReturn(store);
        when(store.expired(SHOP, 7, NOW, null, 1)).thenReturn(List.of(KEY));
        var closure = new Closed(KEY, "coupon");
        var newGeneration = new Key(SHOP, 8, KEY.request());
        when(platform.observe(KEY)).thenReturn(new Pending(), new Closed(newGeneration, "coupon"), closure);
        when(store.release(closure)).thenReturn(RELEASED);

        assertThat(service.reconcileExpired(SHOP, 7, null, 1)).isEqualTo(new Sweep(List.of(PENDING), KEY.request()));
        assertThat(service.reconcileExpired(SHOP, 7, null, 1)).isEqualTo(new Sweep(List.of(REVIEW), KEY.request()));
        verify(store, never()).release(any());
        assertThat(service.reconcileExpired(SHOP, 7, null, 1)).isEqualTo(new Sweep(List.of(RELEASED), KEY.request()));
        verify(store).release(closure);
    }

    @Test
    void disabledSettlementDoesNotTouchTheProvider() {
        var disabled = new CashbackRedemptionSettlement(false, clock, Map.of(Kind.NUVEMSHOP, platform));
        assertThat(disabled.reconcile(KEY)).isEqualTo(DISABLED);
        assertThat(disabled.reconcileExpired(SHOP, 7, null, 1).outcomes()).isEmpty();
        verifyNoInteractions(platform, store);
    }
}
