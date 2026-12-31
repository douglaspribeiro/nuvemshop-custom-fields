package br.com.nuvemcustomfields.cashback;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Expiry/reconciliation job (etapa 2b): without it an expired reservation would hold balance
 * forever. Sweeps every generation (including old ones after reinstall), retries unknown coupon
 * issuance, retires expired coupons and releases holds only after the grace window plus
 * reconciliation. Runs even when the checkout flag is off, so rollback by flag still conciliates
 * what already exists.
 */
final class CashbackCheckoutReconciliationJob {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackCheckoutReconciliationJob.class);
    private static final int BATCH = 50;
    private static final Duration REVIEW_AGED_AFTER = Duration.ofHours(24);

    private final NuvemshopCashbackReservationStore store;
    private final CashbackCouponReservations reservations;
    private final CashbackRedemptionSettlement settlement;
    private final Clock clock;
    private final Counter released;
    private final Counter review;
    private final AtomicLong agedReview = new AtomicLong();

    CashbackCheckoutReconciliationJob(NuvemshopCashbackReservationStore store,
            CashbackCouponReservations reservations, CashbackRedemptionSettlement settlement,
            Clock clock, MeterRegistry meters) {
        this.store = store;
        this.reservations = reservations;
        this.settlement = settlement;
        this.clock = clock;
        this.released = meters == null ? null
                : Counter.builder("cashback.checkout.released").register(meters);
        this.review = meters == null ? null
                : Counter.builder("cashback.checkout.review").register(meters);
        if (meters != null) {
            Gauge.builder("cashback.checkout.review.aged", agedReview, AtomicLong::get).register(meters);
        }
    }

    @Scheduled(fixedDelayString = "${cashback.checkout.reconcile-delay-ms:60000}", initialDelay = 15000)
    public void reconcile() {
        var now = clock.instant();
        for (var key : store.stuckIssuance(now.minusSeconds(60), now, BATCH)) {
            try {
                reservations.reconcile(key);
            } catch (RuntimeException ex) {
                LOG.warn("cashback.checkout.reconcile_issuance_failed reservation={}", key.request());
            }
        }
        for (var key : store.expiredAllGenerations(now, BATCH)) {
            try {
                var outcome = settlement.reconcile(key);
                switch (outcome) {
                    case RELEASED -> {
                        if (released != null) {
                            released.increment();
                        }
                        store.audit(Long.parseLong(key.shop().externalId()), key.generation(), key.request(),
                                null, "RELEASED", null, null, null);
                        LOG.info("cashback.checkout.released store={} generation={} reservation={}",
                                key.shop().externalId(), key.generation(), key.request());
                    }
                    case REVIEW -> {
                        if (review != null) {
                            review.increment();
                        }
                        store.markReview(key, "RECONCILIATION_DIVERGENCE");
                        LOG.warn("cashback.checkout.review store={} generation={} reservation={} reason=RECONCILIATION_DIVERGENCE",
                                key.shop().externalId(), key.generation(), key.request());
                    }
                    case UNAVAILABLE -> {
                        // e.g. installation lost write_coupons: hold stays, operator must look.
                        store.markReview(key, "SETTLEMENT_UNAVAILABLE");
                        LOG.warn("cashback.checkout.review store={} generation={} reservation={} reason=SETTLEMENT_UNAVAILABLE",
                                key.shop().externalId(), key.generation(), key.request());
                    }
                    default -> {
                        // PENDING: grace window or provider uncertainty; next sweep retries.
                    }
                }
            } catch (RuntimeException ex) {
                LOG.warn("cashback.checkout.reconcile_failed reservation={}", key.request());
            }
        }
        long aged = store.agedReviewCount(now.minus(REVIEW_AGED_AFTER));
        agedReview.set(aged);
        if (aged > 0) {
            LOG.warn("cashback.checkout.review_aged count={} olderThanHours={}", aged, REVIEW_AGED_AFTER.toHours());
        }
    }
}
