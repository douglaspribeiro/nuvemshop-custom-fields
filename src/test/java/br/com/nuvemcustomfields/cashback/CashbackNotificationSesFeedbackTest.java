package br.com.nuvemcustomfields.cashback;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import br.com.nuvemcustomfields.cashback.CashbackNotificationSuppressions.Reason;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class CashbackNotificationSesFeedbackTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private final CashbackNotificationSuppressions suppressions = mock(CashbackNotificationSuppressions.class);
    private final CashbackNotificationSesFeedback feedback = new CashbackNotificationSesFeedback(
            new ObjectMapper(),
            new CashbackNotificationSesProperties(true, "host", 587, "user", "secret", "cashback-config",
                    "https://app.example.test", 0, 0, 0),
            suppressions, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void permanentBounceSuppressesTheDestination() throws Exception {
        feedback.ingest(event("Bounce", """
                "bounce": {"bounceType": "Permanent", "timestamp": "2026-12-31T12:00:00.000Z",
                           "bouncedRecipients": [{"emailAddress": "buyer@example.test"}]}"""));
        verify(suppressions).suppress(eq("buyer@example.test"), eq(Reason.BOUNCE), any());
    }

    @Test
    void transientBounceDoesNotSuppress() throws Exception {
        feedback.ingest(event("Bounce", """
                "bounce": {"bounceType": "Transient", "timestamp": "2026-12-31T12:00:00.000Z",
                           "bouncedRecipients": [{"emailAddress": "buyer@example.test"}]}"""));
        verify(suppressions, never()).suppress(any(), any(), any());
    }

    @Test
    void complaintSuppressesEvenWithoutIndividualRecipients() throws Exception {
        feedback.ingest(event("Complaint", """
                "complaint": {"timestamp": "2026-12-31T12:00:00.000Z", "complainedRecipients": []}"""));
        verify(suppressions).suppress(eq("buyer@example.test"), eq(Reason.COMPLAINT), any());
    }

    @Test
    void subscriptionOptOutSuppresses() throws Exception {
        feedback.ingest(event("Subscription", """
                "subscription": {"timestamp": "2026-12-31T12:00:00.000Z",
                                 "newTopicPreferences": {"unsubscribeAll": true}}"""));
        verify(suppressions).suppress(eq("buyer@example.test"), eq(Reason.UNSUBSCRIBE), any());
    }

    @Test
    void eventsFromOtherConfigurationSetsOrWithoutCashbackTagAreIgnored() throws Exception {
        feedback.ingest(event("Complaint", """
                "complaint": {"timestamp": "2026-12-31T12:00:00.000Z",
                              "complainedRecipients": [{"emailAddress": "buyer@example.test"}]}""")
                .replace("cashback-config", "nc39-config"));
        feedback.ingest(event("Complaint", """
                "complaint": {"timestamp": "2026-12-31T12:00:00.000Z",
                              "complainedRecipients": [{"emailAddress": "buyer@example.test"}]}""")
                .replace("\"cashback_event\": [\"17\"]", "\"other_tag\": [\"17\"]"));
        verify(suppressions, never()).suppress(any(), any(), any());
    }

    @Test
    void feedbackNamingSomebodyElseDoesNotSuppressThem() throws Exception {
        feedback.ingest(event("Complaint", """
                "complaint": {"timestamp": "2026-12-31T12:00:00.000Z",
                              "complainedRecipients": [{"emailAddress": "victim@example.test"}]}"""));
        verify(suppressions, never()).suppress(any(), any(), any());
    }

    @Test
    void snsWrappedNotificationIsUnwrapped() throws Exception {
        String inner = event("Bounce", """
                "bounce": {"bounceType": "Permanent", "timestamp": "2026-12-31T12:00:00.000Z",
                           "bouncedRecipients": [{"emailAddress": "buyer@example.test"}]}""");
        String wrapped = "{\"Type\": \"Notification\", \"Message\": "
                + new ObjectMapper().writeValueAsString(inner) + "}";
        feedback.ingest(wrapped);
        verify(suppressions).suppress(eq("buyer@example.test"), eq(Reason.BOUNCE), any());
    }

    private static String event(String type, String detail) {
        return """
                {"eventType": "%s",
                 "mail": {"timestamp": "2026-12-31T11:59:00.000Z",
                          "destination": ["buyer@example.test"],
                          "tags": {"ses:configuration-set": ["cashback-config"],
                                   "cashback_event": ["17"]}},
                 %s}
                """.formatted(type, detail);
    }
}
