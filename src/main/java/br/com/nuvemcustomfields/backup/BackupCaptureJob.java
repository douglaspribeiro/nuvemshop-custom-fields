package br.com.nuvemcustomfields.backup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Semaphore;

/**
 * Scheduled capture. Fail-closed: with {@code backup.capture.enabled=false} (default)
 * the job is a no-op. Global concurrency is bounded, each store additionally holds its
 * DB lease and its own rate limiter, and the slot key (store + day) makes a repeated
 * tick idempotent. Staleness alerting (dead man's switch on last_complete_at) is a
 * rollout prerequisite documented in the marco report, not silently assumed here.
 */
@Component
public class BackupCaptureJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(BackupCaptureJob.class);

    private final BackupProperties properties;
    private final BackupSnapshotStore store;
    private final BackupCaptureService capture;
    private final Semaphore globalPermits;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public BackupCaptureJob(BackupProperties properties, BackupSnapshotStore store,
                            BackupCaptureService capture) {
        this(properties, store, capture, Clock.systemUTC());
    }

    BackupCaptureJob(BackupProperties properties, BackupSnapshotStore store,
                     BackupCaptureService capture, Clock clock) {
        this.properties = properties;
        this.store = store;
        this.capture = capture;
        this.clock = clock;
        this.globalPermits = new Semaphore(properties.capture().maxConcurrentStores());
    }

    @Scheduled(fixedDelayString = "${backup.capture.poll-interval:PT5M}",
            initialDelayString = "${backup.capture.poll-interval:PT5M}")
    public void run() {
        if (!properties.capture().enabled()) return;
        Instant now = clock.instant();
        for (Long storeId : store.dueStores(now, properties.capture().maxConcurrentStores() * 4)) {
            if (!properties.capture().allows(storeId)) continue;
            if (!globalPermits.tryAcquire()) {
                LOGGER.info("backup.job.global_limit_reached");
                return;
            }
            try {
                String slot = "scheduled-" + now.truncatedTo(ChronoUnit.HOURS);
                capture.capture(storeId, "SCHEDULED", slot);
            } catch (RuntimeException failure) {
                LOGGER.warn("backup.job.store_failed store_id={} error={}",
                        storeId, failure.getClass().getSimpleName());
            } finally {
                globalPermits.release();
            }
        }
    }
}
