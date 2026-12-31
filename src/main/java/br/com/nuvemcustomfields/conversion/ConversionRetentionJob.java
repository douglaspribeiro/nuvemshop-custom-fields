package br.com.nuvemcustomfields.conversion;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Expurges telemetry older than {@code conversion.telemetry.retention-days}. Only runs while
 * the module is enabled and a positive retention is configured, so turning the feature off
 * never silently deletes a store's history.
 */
@Component
class ConversionRetentionJob {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConversionRetentionJob.class);
    private static final int BATCH = 5_000;
    private static final int MAX_BATCHES = 20;

    private final ConversionAccess access;
    private final ConversionEvents events;

    ConversionRetentionJob(ConversionAccess access, ConversionEvents events) {
        this.access = access;
        this.events = events;
    }

    @Scheduled(initialDelayString = "${conversion.telemetry.retention-initial-delay-ms:3600000}",
            fixedDelayString = "${conversion.telemetry.retention-delay-ms:86400000}")
    void purge() {
        int removed = purge(Instant.now());
        if (removed > 0) LOGGER.info("conversion.telemetry.retention purged={}", removed);
    }

    int purge(Instant now) {
        var properties = access.properties();
        int retentionDays = properties.telemetry().retention();
        if (!properties.enabled() || retentionDays <= 0) return 0;
        var cutoff = now.minus(Duration.ofDays(retentionDays));
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int removed = events.purgeOlderThan(cutoff, BATCH);
            total += removed;
            if (removed < BATCH) break;
        }
        return total;
    }
}
