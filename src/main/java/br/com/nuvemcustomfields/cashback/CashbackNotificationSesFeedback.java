package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackNotificationSuppressions.Reason;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ingests SES feedback (via the existing SQS consumer) into the cashback
 * suppression list: permanent bounce, complaint and subscription opt-out.
 *
 * <p>Only events carrying this transport's configuration set <em>and</em> a
 * {@code cashback_event} tag are acted on, so winback/activation events that
 * share the queue are ignored here (and vice versa). Transient bounces do not
 * suppress. Replays are idempotent because suppression keeps the first reason.
 * Addresses are never logged.
 */
public class CashbackNotificationSesFeedback {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackNotificationSesFeedback.class);

    private final ObjectMapper json;
    private final CashbackNotificationSesProperties properties;
    private final CashbackNotificationSuppressions suppressions;
    private final Clock clock;

    CashbackNotificationSesFeedback(ObjectMapper json, CashbackNotificationSesProperties properties,
            CashbackNotificationSuppressions suppressions, Clock clock) {
        this.json = json;
        this.properties = properties;
        this.suppressions = suppressions;
        this.clock = clock;
    }

    /** Trusted SQS consumer only. No anonymous/public SES endpoint. */
    public void ingest(String body) throws Exception {
        if (!properties.enabled() || properties.configurationSet() == null) {
            return;
        }
        JsonNode root = json.readTree(body);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Invalid SES event");
        }
        if ("Notification".equals(root.path("Type").asText())) {
            root = json.readTree(root.path("Message").asText());
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Invalid SES notification");
        }
        String type = root.path("eventType").asText(root.path("notificationType").asText());
        if (!java.util.Set.of("Bounce", "Complaint", "Subscription").contains(type)) {
            return;
        }
        var mail = root.path("mail");
        var tags = mail.path("tags");
        if (!properties.configurationSet().equals(tags.path("ses:configuration-set").path(0).asText())
                || !tags.path("cashback_event").path(0).asText().matches("[1-9][0-9]{0,17}")) {
            return;
        }
        long eventId = Long.parseLong(tags.path("cashback_event").path(0).asText());
        var destinations = mail.path("destination");
        if (!destinations.isArray() || destinations.size() != 1) {
            return;
        }
        String destination = destinations.path(0).asText();
        var detail = root.path(type.toLowerCase(Locale.ROOT));
        Instant at = timestamp(detail, mail);
        switch (type) {
            case "Bounce" -> {
                // Only a permanent bounce proves the mailbox is undeliverable.
                if (!"Permanent".equals(detail.path("bounceType").asText())) {
                    return;
                }
                suppressRecipients(detail.path("bouncedRecipients"), destination, Reason.BOUNCE, at, eventId);
            }
            case "Complaint" -> suppressRecipients(detail.path("complainedRecipients"), destination,
                    Reason.COMPLAINT, at, eventId);
            case "Subscription" -> {
                if (optedOut(detail)) {
                    suppressions.suppress(destination, Reason.UNSUBSCRIBE, at);
                    LOG.info("cashback.notification.ses_feedback event_id={} type=Subscription suppressed=true", eventId);
                }
            }
            default -> {
                // Unreachable: type was filtered above.
            }
        }
    }

    private void suppressRecipients(JsonNode recipients, String destination, Reason reason, Instant at, long eventId) {
        boolean matched = false;
        if (recipients.isArray()) {
            for (var recipient : recipients) {
                String address = recipient.path("emailAddress").asText();
                // Bind to the single destination of our tagged message; a
                // feedback loop naming somebody else must not suppress them.
                if (destination.equalsIgnoreCase(address)) {
                    suppressions.suppress(address, reason, at);
                    matched = true;
                }
            }
        }
        if (!matched && (!recipients.isArray() || recipients.size() == 0)) {
            // Some complaint loops omit individual recipients; the unique
            // destination of the tagged message still binds the event.
            suppressions.suppress(destination, reason, at);
            matched = true;
        }
        LOG.info("cashback.notification.ses_feedback event_id={} reason={} suppressed={}", eventId, reason, matched);
    }

    private Instant timestamp(JsonNode detail, JsonNode mail) {
        try {
            return Instant.parse(detail.path("timestamp").asText(mail.path("timestamp").asText()));
        } catch (RuntimeException missingOrInvalid) {
            return clock.instant();
        }
    }

    private boolean optedOut(JsonNode detail) {
        var preferences = detail.path("newTopicPreferences");
        if (preferences.path("unsubscribeAll").asBoolean(false)) {
            return true;
        }
        for (var topic : preferences.path("topicSubscriptionStatus")) {
            if ("OptOut".equals(topic.path("subscriptionStatus").asText())) {
                return true;
            }
        }
        return false;
    }
}
