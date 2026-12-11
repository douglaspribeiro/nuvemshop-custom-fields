package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.SupportApp;
import java.util.List;

public record SupportReplyEvent(Long ticketId, String recipient, String subject, String message,
                                List<Attachment> attachments, SupportApp app) {
    public SupportReplyEvent(Long ticketId, String recipient, String subject, String message) {
        this(ticketId, recipient, subject, message, List.of());
    }

    public SupportReplyEvent(Long ticketId, String recipient, String subject, String message,
                             List<Attachment> attachments) {
        this(ticketId, recipient, subject, message, attachments, SupportApp.CUSTOM_FIELDS);
    }

    public SupportReplyEvent {
        attachments = List.copyOf(attachments);
    }

    public record Attachment(String filename, String contentType, byte[] bytes) {
    }
}
