package br.com.nuvemcustomfields.conversion;

import static br.com.nuvemcustomfields.conversion.ConversionInstallation.PilotAction.*;
import static br.com.nuvemcustomfields.conversion.ConversionInstallation.PilotPhase.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class ConversionPilotPlanTest {
    private final Instant start = Instant.parse("2030-01-31T15:00:00Z");
    private final Instant end = Instant.parse("2030-02-28T15:00:00Z");
    private final ConversionInstallation installation = new ConversionInstallation(10, ZoneId.of("America/Sao_Paulo"));

    @Test
    void monthlyCycleRetainsAccessUpToTheExclusiveEndAfterCancellation() {
        assertThat(installation.pilotPlan(start).phase()).isEqualTo(PREVIEW);
        assertThat(installation.pilotAccess(start)).isFalse();
        assertThat(installation.pilotAccess(start, true)).isTrue();
        installation.changePilotPlan(REQUEST, start);
        assertThat(installation.pilotPlan(start).phase()).isEqualTo(PENDING);
        assertThat(installation.pilotAccess(start)).isFalse();
        installation.changePilotPlan(CONFIRM, start);
        installation.changePilotPlan(CONFIRM, start.plusSeconds(30));
        assertThat(installation.pilotPlan(start)).isEqualTo(new ConversionInstallation.PilotPlan(ACTIVE, end));

        installation.changePilotPlan(CANCEL, start.plusSeconds(60));
        installation.changePilotPlan(CANCEL, start.plusSeconds(120));
        assertThat(installation.pilotPlan(start.plusSeconds(120)).phase()).isEqualTo(CANCEL_SCHEDULED);
        assertThat(installation.pilotAccess(end.minusMillis(1))).isTrue();
        assertThat(installation.pilotPlan(end).phase()).isEqualTo(ENDED);
        assertThat(installation.pilotAccess(end)).isFalse();
    }

    @Test
    void cancelingAnUnconfirmedRequestGrantsNoAccessAndAllowsRetry() {
        installation.changePilotPlan(REQUEST, start);
        installation.changePilotPlan(CANCEL, start);
        installation.changePilotPlan(CONFIRM, start);
        assertThat(installation.pilotPlan(start).phase()).isEqualTo(ENDED);
        installation.changePilotPlan(REQUEST, start);
        assertThat(installation.pilotPlan(start).phase()).isEqualTo(PENDING);
    }
}
