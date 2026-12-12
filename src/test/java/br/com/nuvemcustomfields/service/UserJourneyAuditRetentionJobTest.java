package br.com.nuvemcustomfields.service;

import static br.com.nuvemcustomfields.service.UserJourneyAuditRetentionJob.Mode.DELETE;
import static br.com.nuvemcustomfields.service.UserJourneyAuditRetentionJob.Mode.OFF;
import static br.com.nuvemcustomfields.service.UserJourneyAuditRetentionJob.Mode.SIMULATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.repository.UserJourneyAuditRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.domain.PageRequest;

class UserJourneyAuditRetentionJobTest {
    private static final Instant NOW = Instant.parse("2026-04-01T06:00:00.123456789Z");
    private static final Instant ROUTINE_CUTOFF = Instant.parse("2026-03-02T06:00:00.123456Z");
    private static final Instant IMPORTANT_CUTOFF = Instant.parse("2026-01-01T06:00:00.123456Z");
    private static final PageRequest BATCH = PageRequest.of(0, 500);

    private final UserJourneyAuditRepository audits = mock(UserJourneyAuditRepository.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final Clock clock = Clock.fixed(NOW, ZoneId.of("America/New_York"));

    @Test
    void offDoesNotQueryAudits() {
        job(OFF).run();

        verifyNoInteractions(audits);
        assertEquals(0, metrics.getMeters().size());
    }

    @Test
    void simulationUsesUtcElapsedTimeAcrossDstAndNeverDeletes() {
        when(audits.findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH)).thenReturn(List.of(3L, 4L));

        job(SIMULATE).run();

        var calls = inOrder(audits);
        calls.verify(audits).findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH);
        verifyNoMoreInteractions(audits);
        assertEquals(2, metrics.get("audit.journey.retention.selected").tag("mode", "SIMULATE").counter().count());
        assertEquals(1, runs("SIMULATE", "success"));
    }

    @Test
    void deletionReusesBothStrictCutoffsAndOnlySendsSelectedIds() {
        var ids = List.of(7L, 8L);
        when(audits.findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH)).thenReturn(ids, List.of());
        when(audits.deleteExpiredIds(ids, ROUTINE_CUTOFF, IMPORTANT_CUTOFF)).thenReturn(1);
        var job = job(DELETE);

        job.run();
        job.run();

        var calls = inOrder(audits);
        calls.verify(audits).findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH);
        calls.verify(audits).deleteExpiredIds(ids, ROUTINE_CUTOFF, IMPORTANT_CUTOFF);
        calls.verify(audits).findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH);
        verifyNoMoreInteractions(audits);
        assertEquals(2, runs("DELETE", "success"));
        assertEquals(2, metrics.get("audit.journey.retention.selected").tag("mode", "DELETE").counter().count());
        assertEquals(1, metrics.get("audit.journey.retention.deleted").counter().count());
    }

    @Test
    void failedDeleteDoesNotCountRowsAndNextRunRetriesTheBatch() {
        var ids = List.of(1L);
        when(audits.findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH)).thenReturn(ids);
        when(audits.deleteExpiredIds(ids, ROUTINE_CUTOFF, IMPORTANT_CUTOFF))
                .thenThrow(new TransientDataAccessResourceException("unavailable"))
                .thenReturn(1);
        var job = job(DELETE);

        job.run();
        assertEquals(0, metrics.find("audit.journey.retention.deleted").counters().size());
        job.run();

        var calls = inOrder(audits);
        for (int attempt = 0; attempt < 2; attempt++) {
            calls.verify(audits).findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH);
            calls.verify(audits).deleteExpiredIds(ids, ROUTINE_CUTOFF, IMPORTANT_CUTOFF);
        }
        verifyNoMoreInteractions(audits);
        assertEquals(1, runs("DELETE", "failed"));
        assertEquals(1, runs("DELETE", "success"));
        assertEquals(1, metrics.get("audit.journey.retention.deleted").counter().count());
    }

    @Test
    void failedSelectionSkipsDeletion() {
        when(audits.findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH))
                .thenThrow(new TransientDataAccessResourceException("unavailable"));

        job(DELETE).run();

        var calls = inOrder(audits);
        calls.verify(audits).findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, BATCH);
        verifyNoMoreInteractions(audits);
        assertEquals(1, runs("DELETE", "failed"));
        assertEquals(0, metrics.find("audit.journey.retention.deleted").counters().size());
    }

    private UserJourneyAuditRetentionJob job(UserJourneyAuditRetentionJob.Mode mode) {
        return new UserJourneyAuditRetentionJob(audits, metrics, mode, clock);
    }

    private double runs(String mode, String result) {
        return metrics.get("audit.journey.retention.runs").tags("mode", mode, "result", result).counter().count();
    }
}
