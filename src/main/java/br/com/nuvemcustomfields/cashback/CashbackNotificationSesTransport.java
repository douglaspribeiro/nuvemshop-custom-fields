package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackNotificationDelivery.Transport;
import br.com.nuvemcustomfields.cashback.CashbackNotificationDelivery.TransportResult;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import javax.net.ssl.SSLException;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * SES SMTP transport for buyer cashback e-mail (etapa 2c).
 *
 * <p>Uses its own {@link JavaMailSenderImpl} — never the shared
 * {@code TrackedMailSender}, whose store history and anti-duplicate guard are
 * keyed by store and would mix buyer mail into store mail. The caller
 * ({@link CashbackNotificationDelivery}) owns claim/retry/backoff; this class
 * only classifies one bounded submission:
 *
 * <ul>
 *   <li>SMTP 4xx reply, connection refused/DNS/TLS failure before submission
 *       &rarr; {@code TEMPORARY_REJECTION} (proved not accepted; the queue
 *       retries after 1/2/4 minutes, at most {@code MAX_ATTEMPTS} attempts);</li>
 *   <li>SMTP 5xx reply, authentication failure, invalid message
 *       &rarr; {@code PERMANENT_REJECTION} (terminal {@code FAILED});</li>
 *   <li>timeout or any failure without proof of rejection
 *       &rarr; {@code UNKNOWN} (terminal {@code UNCERTAIN}, never resent).</li>
 * </ul>
 *
 * Recipient, subject, body and credentials are never logged.
 */
final class CashbackNotificationSesTransport implements Transport {
    private static final Logger LOG = LoggerFactory.getLogger(CashbackNotificationSesTransport.class);
    static final String UNSUBSCRIBE_PATH = "/cashback/notifications/unsubscribe";

    private final JavaMailSender sender;
    private final CashbackNotificationSesProperties properties;
    private final CashbackNotificationSuppressions suppressions;
    private final Clock clock;

    CashbackNotificationSesTransport(JavaMailSender sender, CashbackNotificationSesProperties properties,
            CashbackNotificationSuppressions suppressions, Clock clock) {
        if (!properties.configured()) {
            throw new IllegalStateException(
                    "Transporte SES do cashback habilitado sem configuração completa "
                            + "(host/porta/usuário/senha/configuration-set/origem HTTPS).");
        }
        this.sender = sender;
        this.properties = properties;
        this.suppressions = suppressions;
        this.clock = clock;
    }

    /** Builds the dedicated, timeout-bounded SES SMTP sender. */
    static JavaMailSenderImpl smtpSender(CashbackNotificationSesProperties properties) {
        var sender = new JavaMailSenderImpl();
        sender.setHost(properties.host());
        sender.setPort(properties.port());
        sender.setUsername(properties.username());
        sender.setPassword(properties.password());
        sender.setDefaultEncoding("UTF-8");
        var smtp = sender.getJavaMailProperties();
        smtp.setProperty("mail.smtp.auth", "true");
        smtp.setProperty("mail.smtp.starttls.enable", "true");
        smtp.setProperty("mail.smtp.starttls.required", "true");
        smtp.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        smtp.setProperty("mail.smtp.connectiontimeout", String.valueOf(properties.connectionTimeoutMs()));
        smtp.setProperty("mail.smtp.timeout", String.valueOf(properties.readTimeoutMs()));
        smtp.setProperty("mail.smtp.writetimeout", String.valueOf(properties.writeTimeoutMs()));
        return sender;
    }

    @Override
    public TransportResult submit(long eventId, String from, CashbackNotificationEmails.Message email) {
        if (!CashbackNotificationEmails.isMailbox(from)
                || !CashbackNotificationEmails.isMailbox(email.recipient())
                || email.subject() == null || email.subject().isBlank() || email.subject().length() > 200
                || email.subject().contains("\r") || email.subject().contains("\n")
                || email.text() == null || email.text().isBlank() || email.text().length() > 10_000) {
            LOG.warn("cashback.notification.transport event_id={} result=PERMANENT_REJECTION reason=invalid_message", eventId);
            return TransportResult.PERMANENT_REJECTION;
        }
        String unsubscribeUrl;
        try {
            // Committed before SMTP (REQUIRES_NEW): a rollback after SES
            // accepts must not leave the buyer with a dead unsubscribe link.
            String token = suppressions.issueUnsubscribeToken(email.recipient(), clock.instant());
            unsubscribeUrl = properties.publicOrigin() + UNSUBSCRIBE_PATH + "?token=" + token;
        } catch (RuntimeException beforeSubmission) {
            // Nothing reached SES yet, so the bounded queue retry is safe.
            LOG.warn("cashback.notification.transport event_id={} result=TEMPORARY_REJECTION reason=unsubscribe_token error_type={}",
                    eventId, beforeSubmission.getClass().getSimpleName());
            return TransportResult.TEMPORARY_REJECTION;
        }
        try {
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(from);
            helper.setTo(email.recipient());
            helper.setSubject(email.subject().strip());
            helper.setText(email.text(), false);
            // Configuration set routes bounce/complaint/subscription events to
            // the SQS feedback queue; the tag binds them back to this event.
            message.setHeader("X-SES-CONFIGURATION-SET", properties.configurationSet());
            message.setHeader("X-SES-MESSAGE-TAGS", "cashback_event=" + eventId);
            message.setHeader("List-Unsubscribe", "<" + unsubscribeUrl + ">");
            message.setHeader("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
            sender.send(message);
            LOG.info("cashback.notification.transport event_id={} result=ACCEPTED", eventId);
            return TransportResult.ACCEPTED;
        } catch (MessagingException | RuntimeException failure) {
            var result = classify(failure);
            LOG.warn("cashback.notification.transport event_id={} result={} error_type={} smtp_code={}",
                    eventId, result, failure.getClass().getSimpleName(), smtpCode(failure));
            return result;
        }
    }

    static TransportResult classify(Throwable failure) {
        Integer code = smtpCode(failure);
        if (code != null) {
            // An explicit SMTP reply proves SES did not accept the message.
            if (code >= 400 && code <= 499) {
                return code == 535 ? TransportResult.PERMANENT_REJECTION : TransportResult.TEMPORARY_REJECTION;
            }
            if (code >= 500 && code <= 599) {
                return TransportResult.PERMANENT_REJECTION;
            }
        }
        boolean preSubmission = false;
        boolean partialSend = false;
        for (var current : chain(failure)) {
            if (current instanceof MailAuthenticationException || current instanceof AuthenticationFailedException) {
                return TransportResult.PERMANENT_REJECTION;
            }
            if (current instanceof MailPreparationException) {
                return TransportResult.PERMANENT_REJECTION;
            }
            if (current instanceof SendFailedException sendFailed
                    && sendFailed.getValidSentAddresses() != null
                    && sendFailed.getValidSentAddresses().length > 0) {
                partialSend = true;
            }
            if (current instanceof ConnectException || current instanceof UnknownHostException
                    || current instanceof SSLException) {
                // Never reached MAIL FROM, so nothing could have been accepted.
                preSubmission = true;
            }
            if (current instanceof SocketTimeoutException) {
                // The reply may have been lost after DATA: never resend.
                return TransportResult.UNKNOWN;
            }
        }
        if (partialSend) {
            return TransportResult.UNKNOWN;
        }
        return preSubmission ? TransportResult.TEMPORARY_REJECTION : TransportResult.UNKNOWN;
    }

    private static Integer smtpCode(Throwable failure) {
        for (var current : chain(failure)) {
            int code = current instanceof SMTPSendFailedException smtp ? smtp.getReturnCode()
                    : current instanceof SMTPAddressFailedException smtp ? smtp.getReturnCode() : -1;
            if (code >= 400 && code <= 599) {
                return code;
            }
        }
        return null;
    }

    private static Iterable<Throwable> chain(Throwable failure) {
        var ordered = new java.util.ArrayList<Throwable>();
        var pending = new ArrayDeque<Throwable>();
        var visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        pending.add(failure);
        while (!pending.isEmpty() && visited.size() < 64) {
            var current = pending.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            ordered.add(current);
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
            if (current instanceof MessagingException mail && mail.getNextException() != null) {
                pending.add(mail.getNextException());
            }
            if (current instanceof MailSendException mail) {
                for (var nested : mail.getMessageExceptions()) {
                    if (nested != null) {
                        pending.add(nested);
                    }
                }
            }
        }
        return ordered;
    }
}
