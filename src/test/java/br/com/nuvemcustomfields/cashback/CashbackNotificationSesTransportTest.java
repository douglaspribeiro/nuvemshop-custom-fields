package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.cashback.CashbackNotificationDelivery.TransportResult;
import br.com.nuvemcustomfields.cashback.CashbackNotificationEmails.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Properties;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

class CashbackNotificationSesTransportTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final Message EMAIL = new Message("buyer@example.test", "Seu cashback", "Saldo disponível");
    private static final CashbackNotificationSesProperties PROPS = new CashbackNotificationSesProperties(
            true, "email-smtp.example.test", 587, "user", "secret", "cashback-config",
            "https://app.example.test", 5_000, 10_000, 10_000);

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final CashbackNotificationSuppressions suppressions = mock(CashbackNotificationSuppressions.class);
    private final CashbackNotificationSesTransport transport = new CashbackNotificationSesTransport(
            sender, PROPS, suppressions, Clock.fixed(NOW, ZoneOffset.UTC));

    CashbackNotificationSesTransportTest() {
        when(sender.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        when(suppressions.issueUnsubscribeToken(eq("buyer@example.test"), eq(NOW)))
                .thenReturn("A".repeat(43));
    }

    @Test
    void acceptedSendCarriesConfigurationSetTagAndOneClickUnsubscribe() throws Exception {
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL)).isEqualTo(TransportResult.ACCEPTED);

        var sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(sent.capture());
        var message = sent.getValue();
        assertThat(message.getHeader("X-SES-CONFIGURATION-SET")).containsExactly("cashback-config");
        assertThat(message.getHeader("X-SES-MESSAGE-TAGS")).containsExactly("cashback_event=17");
        assertThat(message.getHeader("List-Unsubscribe")).containsExactly(
                "<https://app.example.test/cashback/notifications/unsubscribe?token=" + "A".repeat(43) + ">");
        assertThat(message.getHeader("List-Unsubscribe-Post")).containsExactly("List-Unsubscribe=One-Click");
        assertThat(message.getFrom()[0].toString()).isEqualTo("cashback@example.test");
        assertThat(message.getSubject()).isEqualTo("Seu cashback");
    }

    @Test
    void smtp4xxIsProvedTemporaryAnd5xxIsPermanent() {
        doThrow(smtpFailure(451)).when(sender).send(any(MimeMessage.class));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL))
                .isEqualTo(TransportResult.TEMPORARY_REJECTION);

        doThrow(smtpFailure(550)).when(sender).send(any(MimeMessage.class));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL))
                .isEqualTo(TransportResult.PERMANENT_REJECTION);
    }

    @Test
    void timeoutAfterSubmissionIsUnknownAndNeverRetried() {
        doThrow(new MailSendException("lost", new SocketTimeoutException("read timed out")))
                .when(sender).send(any(MimeMessage.class));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL)).isEqualTo(TransportResult.UNKNOWN);
    }

    @Test
    void connectionFailureBeforeSubmissionIsTemporary() {
        doThrow(new MailSendException("refused", new ConnectException("Connection refused")))
                .when(sender).send(any(MimeMessage.class));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL))
                .isEqualTo(TransportResult.TEMPORARY_REJECTION);
    }

    @Test
    void authenticationFailureIsPermanent() {
        doThrow(new MailAuthenticationException("bad credentials")).when(sender).send(any(MimeMessage.class));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL))
                .isEqualTo(TransportResult.PERMANENT_REJECTION);
    }

    @Test
    void unclassifiedFailureIsUnknown() {
        doThrow(new MailSendException("???")).when(sender).send(any(MimeMessage.class));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL)).isEqualTo(TransportResult.UNKNOWN);
    }

    @Test
    void invalidMessageFailsPermanentlyWithoutTouchingSmtp() {
        assertThat(transport.submit(17L, "not-an-address", EMAIL)).isEqualTo(TransportResult.PERMANENT_REJECTION);
        assertThat(transport.submit(17L, "cashback@example.test",
                new Message("buyer@example.test", "bad\nsubject", "body")))
                .isEqualTo(TransportResult.PERMANENT_REJECTION);
        verify(sender, never()).send(any(MimeMessage.class));
    }

    @Test
    void unsubscribeTokenFailureIsTemporaryBecauseNothingWasSent() {
        when(suppressions.issueUnsubscribeToken(any(), any())).thenThrow(new IllegalStateException("db down"));
        assertThat(transport.submit(17L, "cashback@example.test", EMAIL))
                .isEqualTo(TransportResult.TEMPORARY_REJECTION);
        verify(sender, never()).send(any(MimeMessage.class));
    }

    @Test
    void incompleteConfigurationFailsFastAndSecretsStayOutOfToString() {
        var incomplete = new CashbackNotificationSesProperties(true, null, 587, null, null, null, null, 0, 0, 0);
        assertThat(incomplete.configured()).isFalse();
        assertThatThrownBy(() -> new CashbackNotificationSesTransport(sender, incomplete, suppressions,
                Clock.fixed(NOW, ZoneOffset.UTC))).isInstanceOf(IllegalStateException.class);
        assertThat(PROPS.toString()).doesNotContain("secret").doesNotContain("user");
        assertThat(PROPS.configured()).isTrue();
    }

    private static MailSendException smtpFailure(int code) {
        var smtp = new SMTPSendFailedException("DATA", code, "rejected", null, null, null, null);
        return new MailSendException("send failed", null, Map.of(new Object(), smtp));
    }
}
