package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.repository.UserJourneyAuditRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class UserJourneyAuditRetentionJob {
    private static final Logger LOGGER = LoggerFactory.getLogger(UserJourneyAuditRetentionJob.class);
    private static final Duration RETENTION = Duration.ofDays(90);
    private static final PageRequest BATCH = PageRequest.of(0, 500);

    enum Mode { OFF, SIMULATE, DELETE }

    private final UserJourneyAuditRepository audits;
    private final MeterRegistry metrics;
    private final Mode mode;
    private final Clock clock;

    @Autowired
    public UserJourneyAuditRetentionJob(UserJourneyAuditRepository audits, MeterRegistry metrics,
            @Value("${audit.journey.retention.mode:OFF}") Mode mode) {
        this(audits, metrics, mode, Clock.systemUTC());
    }

    UserJourneyAuditRetentionJob(UserJourneyAuditRepository audits, MeterRegistry metrics, Mode mode, Clock clock) {
        this.audits = audits;
        this.metrics = metrics;
        this.mode = mode;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT1H")
    public void run() {
        if (mode == Mode.OFF) return;

        Instant cutoff = clock.instant().minus(RETENTION).truncatedTo(ChronoUnit.MICROS);
        int selected;
        int deleted = 0;
        try {
            var ids = audits.findExpiredIds(cutoff, BATCH);
            selected = ids.size();
            if (mode == Mode.DELETE && !ids.isEmpty()) {
                deleted = audits.deleteExpiredIds(ids, cutoff);
            }
        } catch (RuntimeException ex) {
            metrics.counter("audit.journey.retention.runs", "mode", mode.name(), "result", "failed").increment();
            LOGGER.warn("audit.journey.retention.failed mode={} cutoff={} type={}",
                    mode, cutoff, ex.getClass().getSimpleName());
            return;
        }

        metrics.counter("audit.journey.retention.runs", "mode", mode.name(), "result", "success").increment();
        metrics.counter("audit.journey.retention.selected", "mode", mode.name()).increment(selected);
        if (mode == Mode.DELETE) {
            metrics.counter("audit.journey.retention.deleted").increment(deleted);
        }
        LOGGER.info("audit.journey.retention.batch mode={} cutoff={} selected={} deleted={} limit={}",
                mode, cutoff, selected, deleted, BATCH.getPageSize());
    }
}
