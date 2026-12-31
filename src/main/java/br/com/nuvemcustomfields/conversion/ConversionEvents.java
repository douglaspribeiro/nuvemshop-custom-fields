package br.com.nuvemcustomfields.conversion;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ConversionEvents {
    private final JdbcTemplate jdbc;

    ConversionEvents(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    enum Kind { IMPRESSION, CLICK, CONFIRMED_ADD }

    void record(long campaignId, Kind type, UUID eventId, Instant at) {
        // The campaign foreign key scopes each row to its installation.
        jdbc.update("""
                INSERT INTO conversion_campaign_events (campaign_id, event_type, event_id, recorded_at)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE event_id = conversion_campaign_events.event_id
                """, campaignId, type.name(), eventId.toString(), utc(at));
    }

    Counts counts(String installationId, long campaignId, Instant from, Instant until) {
        return jdbc.queryForObject("""
                SELECT COUNT(CASE WHEN e.event_type = 'IMPRESSION' THEN 1 END),
                       COUNT(CASE WHEN e.event_type = 'CLICK' THEN 1 END),
                       COUNT(CASE WHEN e.event_type = 'CONFIRMED_ADD' THEN 1 END)
                FROM conversion_campaign_events e JOIN conversion_campaigns c ON c.id = e.campaign_id
                WHERE c.installation_id = ? AND c.id = ? AND e.recorded_at >= ? AND e.recorded_at < ?
                """, (rs, row) -> new Counts(rs.getLong(1), rs.getLong(2), rs.getLong(3)),
                installationId, campaignId, utc(from), utc(until));
    }

    /** Retention purge in bounded batches; returns rows removed in this batch. */
    int purgeOlderThan(Instant cutoff, int batchSize) {
        return jdbc.update("""
                DELETE FROM conversion_campaign_events WHERE recorded_at < ? LIMIT ?
                """, utc(cutoff), Math.max(1, Math.min(batchSize, 10_000)));
    }

    private static LocalDateTime utc(Instant time) {
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    record Input(long campaignId, Kind kind, UUID eventId) {}

    record Counts(long impressions, long clicks, long confirmedAdds) {}
}
