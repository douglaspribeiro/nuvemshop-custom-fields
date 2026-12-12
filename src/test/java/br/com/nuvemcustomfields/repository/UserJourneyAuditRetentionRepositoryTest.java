package br.com.nuvemcustomfields.repository;

import br.com.nuvemcustomfields.entity.UserJourneyAudit;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = "spring.sql.init.mode=never")
class UserJourneyAuditRetentionRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-12-11T12:00:00Z");
    private static final Instant ROUTINE_CUTOFF = NOW.minus(30, ChronoUnit.DAYS);
    private static final Instant IMPORTANT_CUTOFF = NOW.minus(90, ChronoUnit.DAYS);

    @Autowired UserJourneyAuditRepository audits;

    @Test
    void classifiesExistingEventsAndReappliesEveryRuleWhenDeleting() {
        var oldRoutine = event(31, "GET", "AdminController.index", "/admin", "COMPLETED");
        var oldDisplay = event(32, "POST", "MerchantRateBoxController.display", "/admin/rate-box/display", "COMPLETED");
        var routineAtCutoff = event(30, "GET", "AdminController.products", "/admin/products", "COMPLETED");
        var failedVisit = event(31, "GET", "AdminController.index", "/admin", "ERROR");
        var recentChange = event(89, "POST", "AdminController.addField", "/admin/products/{id}/fields", "COMPLETED");
        var importantAtCutoff = event(90, "GET", "AdminController.fields", "/admin/products/{id}/fields", "COMPLETED");
        var oldChange = event(91, "POST", "AdminController.addField", "/admin/products/{id}/fields", "COMPLETED");
        var oldUnknown = event(92, "GET", "NewController.view", "/admin/new-view", "COMPLETED");
        var oldRating = event(91, "POST", "MerchantRateBoxController.rate", "/admin/rate-box/{id}/rate", "COMPLETED");
        var billingRoute = event(365, "GET", "AdminController.index", "/admin/billing", "COMPLETED");
        var oldPaymentAction = event(365, "POST", "AdminController.payWithEfi", "/admin/legacy", "REJECTED");
        var planContext = event(365, "POST", "AdminController.legacy", "/admin/legacy", "COMPLETED");
        planContext.selectedPlan = "PREMIUM";
        var rows = List.of(oldRoutine, oldDisplay, routineAtCutoff, failedVisit, recentChange, importantAtCutoff,
                oldChange, oldUnknown, oldRating, billingRoute, oldPaymentAction, planContext);
        audits.saveAllAndFlush(rows);

        assertThat(audits.findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, PageRequest.of(0, 2)))
                .containsExactly(oldUnknown.id, oldChange.id);
        assertThat(audits.findExpiredIds(ROUTINE_CUTOFF, IMPORTANT_CUTOFF, PageRequest.of(0, 500)))
                .containsExactly(oldUnknown.id, oldChange.id, oldRating.id, oldDisplay.id, oldRoutine.id);

        var allIds = rows.stream().map(row -> row.id).toList();
        assertThat(audits.deleteExpiredIds(allIds, ROUTINE_CUTOFF, IMPORTANT_CUTOFF)).isEqualTo(5);
        assertThat(audits.findAll()).extracting(row -> row.id).containsExactlyInAnyOrder(
                routineAtCutoff.id, failedVisit.id, recentChange.id, importantAtCutoff.id,
                billingRoute.id, oldPaymentAction.id, planContext.id);
    }

    private UserJourneyAudit event(int age, String method, String action, String route, String outcome) {
        var event = new UserJourneyAudit();
        event.occurredAt = NOW.minus(age, ChronoUnit.DAYS);
        event.storeId = 55001L;
        event.journeyId = "journey";
        event.actor = "MERCHANT";
        event.method = method;
        event.action = action;
        event.route = route;
        event.outcome = outcome;
        return event;
    }
}
