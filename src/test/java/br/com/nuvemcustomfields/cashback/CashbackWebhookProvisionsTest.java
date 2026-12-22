package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.Failure;
import br.com.nuvemcustomfields.cashback.CashbackOrderQueue.ReplayReason;
import br.com.nuvemcustomfields.cashback.CashbackWebhookProvisions.Progress;
import br.com.nuvemcustomfields.cashback.CashbackWebhookProvisions.Provision;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CashbackWebhookProvisionsTest {
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Timestamp TIME = Timestamp.from(NOW);
    private static final Provision WORK = new Provision(991, 2, "https://cashback.test/hook", 1, "lease");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CashbackWebhookProvisions provisions = new CashbackWebhookProvisions(db,
            Clock.fixed(NOW, ZoneOffset.UTC), "721");

    @Test
    void leasesOnlyCurrentDueProvisionAndCannotPublishAfterReinstallation() {
        when(db.query(contains("FOR UPDATE SKIP LOCKED"), mapper(), eq("721"), eq(TIME), eq(TIME), eq(TIME)))
                .thenReturn(List.of(WORK));
        assertThat(provisions.claim()).contains(WORK);
        verify(db).update(contains("SET state = 'RUNNING'"), eq(1), eq("lease"),
                eq(Timestamp.from(NOW.plusSeconds(180))), eq("721"), eq(991L), eq(2L));
        provisions.finish(WORK, null);
        verify(db, never()).update(contains("SET state = ?, next_attempt"), any(Object[].class));
    }

    @Test
    void persistsRateLimitOnlyForCurrentLease() {
        currentInstallation();
        Timestamp due = Timestamp.from(NOW.plusSeconds(70));
        when(db.update(contains("AND state = 'RUNNING' AND claim_token"), eq("PENDING"), eq(due), eq("RATE_LIMIT"),
                eq("721"), eq(991L), eq(2L), eq("lease"), eq(TIME))).thenReturn(1);
        provisions.finish(WORK, new Failure("RATE_LIMIT", true, due.toInstant()));
        verify(db).update(contains("SET orders_retry_after"), eq(due), eq(due), eq("721"), eq(991L), eq(2L));
    }

    @Test
    void readsTheSharedPauseAndDefersOnlyTheCurrentLeaseWithoutSpendingAnAttempt() throws SQLException {
        Timestamp due = Timestamp.from(NOW.plusSeconds(70));
        var row = mock(ResultSet.class);
        when(row.getString("token_ciphertext")).thenReturn("protected");
        when(row.getString("scopes")).thenReturn("read_orders");
        when(row.getTimestamp("orders_retry_after")).thenReturn(due);
        when(db.query(contains("p.claim_until > ?"), mapper(), eq("721"), eq(991L), eq(2L), eq("lease"), eq(TIME)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        assertThat(provisions.credential(WORK)).hasValueSatisfying(access ->
                assertThat(access.pauseUntil(NOW)).isEqualTo(due.toInstant()));

        provisions.defer(WORK, due.toInstant());
        verify(db).update(contains("attempts = attempts - 1"), eq(due), eq("721"), eq(991L), eq(2L),
                eq("lease"), eq(TIME));
    }

    @Test
    void operatorCanRestoreOnlyFailedCurrentGenerationAndRecordsAudit() {
        assertThat(provisions.replay(991, 1, "operator", ReplayReason.OPERATOR_REVIEW)).isFalse();
        currentInstallation();
        when(db.query(contains("AND state = 'FAILED' FOR UPDATE"), mapper(), eq("721"), eq(991L), eq(2L)))
                .thenReturn(List.of(new Progress("FAILED", 5, "RATE_LIMIT"))).thenReturn(List.of());
        assertThat(provisions.replay(991, 2, "operator", ReplayReason.OPERATOR_REVIEW)).isTrue();
        assertThat(provisions.replay(991, 2, "operator", ReplayReason.OPERATOR_REVIEW)).isFalse();
        var operations = inOrder(db);
        operations.verify(db).update(contains("INSERT INTO cashback_webhook_provision_replays"), eq("721"), eq(991L),
                eq(2L), eq("operator"), eq("OPERATOR_REVIEW"), eq(TIME), eq(5), eq("RATE_LIMIT"));
        operations.verify(db).update(contains("SET state = 'PENDING', attempts = 0"), eq(TIME),
                eq("721"), eq(991L), eq(2L));
    }

    private void currentInstallation() {
        when(db.query(contains("SELECT generation FROM cashback_installations"), mapper(),
                eq("721"), eq(991L), eq(2L))).thenReturn(List.of(2L));
    }

    private static RowMapper<Object> mapper() {
        return any();
    }
}
