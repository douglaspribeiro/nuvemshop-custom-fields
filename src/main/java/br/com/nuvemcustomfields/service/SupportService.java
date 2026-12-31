package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.SupportAttachment;
import br.com.nuvemcustomfields.entity.SupportApp;
import br.com.nuvemcustomfields.entity.SupportMessage;
import br.com.nuvemcustomfields.entity.SupportMessageAuthor;
import br.com.nuvemcustomfields.entity.SupportTicket;
import br.com.nuvemcustomfields.entity.SupportTicketStatus;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.repository.SupportAttachmentRepository;
import br.com.nuvemcustomfields.repository.SupportMessageRepository;
import br.com.nuvemcustomfields.repository.SupportTicketRepository;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
public class SupportService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SupportService.class);

    private static final int SUBJECT_MAX_LENGTH = 160;
    private static final int MESSAGE_MAX_LENGTH = 5000;

    private final SupportTicketRepository ticketRepository;
    private final SupportMessageRepository messageRepository;
    private final SupportAttachmentRepository attachmentRepository;
    private final StoreRepository storeRepository;
    private final DiscordSupportWebhookClient discord;
    private final ApplicationEventPublisher events;

    public SupportService(
            SupportTicketRepository ticketRepository,
            SupportMessageRepository messageRepository,
            SupportAttachmentRepository attachmentRepository,
            StoreRepository storeRepository,
            DiscordSupportWebhookClient discord,
            ApplicationEventPublisher events
    ) {
        this.ticketRepository = ticketRepository;
        this.messageRepository = messageRepository;
        this.attachmentRepository = attachmentRepository;
        this.storeRepository = storeRepository;
        this.discord = discord;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<SupportTicket> ticketsForStore(Long storeId, SupportApp app) {
        return ticketRepository.findByStoreIdAndAppOrderByLastMessageAtDesc(storeId, app);
    }

    @Transactional(readOnly = true)
    public List<SupportTicket> allTickets() {
        return ordered(ticketRepository.findAllByOrderByLastMessageAtDesc());
    }

    @Transactional(readOnly = true)
    public List<TicketSummary> customFieldTickets() {
        return ordered(ticketRepository.findByAppOrderByLastMessageAtDesc(SupportApp.CUSTOM_FIELDS)).stream()
                .map(TicketSummary::from).toList();
    }

    @Transactional(readOnly = true)
    public Optional<TicketSummary> customFieldTicket(Long id) {
        return ticketRepository.findByIdAndApp(id, SupportApp.CUSTOM_FIELDS).map(TicketSummary::from);
    }

    public record TicketSummary(Long id, Long storeId, SupportApp app, String subject, SupportTicketStatus status,
                                Instant lastMessageAt) {
        private static TicketSummary from(SupportTicket ticket) {
            return new TicketSummary(ticket.getId(), ticket.getStoreId(), ticket.getApp(), ticket.getSubject(),
                    ticket.getStatus(), ticket.getLastMessageAt());
        }
    }

    private static List<SupportTicket> ordered(List<SupportTicket> tickets) {
        return tickets.stream()
                .sorted(java.util.Comparator.comparing((SupportTicket ticket) -> ticket.getStatus() != SupportTicketStatus.OPEN)
                        .thenComparing(ticket -> !ticket.isPriority())
                        .thenComparing(SupportTicket::getLastMessageAt, java.util.Comparator.reverseOrder()))
                .toList();
    }

    /** Store names for ticket lists, so operators do not work from bare IDs. */
    @Transactional(readOnly = true)
    public Map<Long, String> storeNames(java.util.Collection<Long> storeIds) {
        var names = new java.util.HashMap<Long, String>();
        storeRepository.findAllById(storeIds).forEach(store -> {
            if (store.getStoreName() != null && !store.getStoreName().isBlank())
                names.put(store.getStoreId(), store.getStoreName());
        });
        return names;
    }

    @Transactional(readOnly = true)
    public long openTickets() {
        return ticketRepository.countByStatus(SupportTicketStatus.OPEN);
    }

    @Transactional(readOnly = true)
    public SupportTicket requireStoreTicket(Long ticketId, Long storeId) {
        return ticketRepository.findByIdAndStoreId(ticketId, storeId)
                .orElseThrow(() -> new IllegalArgumentException("Chamado nao encontrado para esta loja."));
    }

    @Transactional(readOnly = true)
    public SupportTicket requireStoreTicket(Long ticketId, Long storeId, SupportApp app) {
        var ticket = requireStoreTicket(ticketId, storeId);
        if (ticket.getApp() != app) {
            throw new IllegalArgumentException("Chamado nao encontrado para este aplicativo.");
        }
        return ticket;
    }

    @Transactional(readOnly = true)
    public SupportTicket requireTicket(Long ticketId) {
        return ticketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Chamado nao encontrado."));
    }

    @Transactional(readOnly = true)
    public List<SupportMessage> messages(Long ticketId) {
        return messageRepository.findByTicketIdOrderByCreatedAtAsc(ticketId);
    }

    @Transactional(readOnly = true)
    public Map<Long, List<SupportAttachmentRepository.Summary>> attachmentsByMessage(Long ticketId) {
        return attachmentRepository.summaries(ticketId).stream()
                .collect(Collectors.groupingBy(SupportAttachmentRepository.Summary::getMessageId));
    }

    @Transactional(readOnly = true)
    public Optional<SupportAttachment> attachment(Long ticketId, Long attachmentId) {
        return attachmentRepository.findByIdAndMessageTicketId(attachmentId, ticketId);
    }

    @Transactional(readOnly = true)
    public Optional<SupportAttachment> storeAttachment(Long ticketId, Long attachmentId, Long storeId, SupportApp app) {
        return ticketRepository.findByIdAndStoreId(ticketId, storeId)
                .filter(ticket -> ticket.getApp() == app)
                .flatMap(ticket -> attachmentRepository.findForStore(attachmentId, ticketId, storeId));
    }

    @Transactional(readOnly = true)
    public Store requireTicketStore(SupportTicket ticket) {
        return storeRepository.findByStoreId(ticket.getStoreId())
                .orElseThrow(() -> new IllegalArgumentException("Loja do chamado nao encontrada."));
    }

    @Transactional
    public SupportTicket openTicket(Store store, String subject, String message) {
        return openTicket(store, subject, message, List.of());
    }

    @Transactional
    public SupportTicket openTicket(Store store, String subject, String message, List<SupportReplyEvent.Attachment> attachments) {
        return openTicket(store, SupportApp.CUSTOM_FIELDS, subject, message, attachments);
    }

    @Transactional
    public SupportTicket openTicket(Store store, SupportApp app, String subject, String message,
                                    List<SupportReplyEvent.Attachment> attachments) {
        SupportTicket ticket = openTicket(store.getStoreId(), app, subject, message,
                store.getEffectivePlan(), attachments);
        notifyDiscord(() -> discord.sendNewTicket(store, ticket), ticket.getId(), "new_ticket");
        return ticket;
    }

    @Transactional
    public SupportTicket openAutomatedTicket(Long storeId, String subject, String message) {
        if (storeId == null) {
            throw new IllegalArgumentException("Identificador da loja nao informado.");
        }
        return openTicket(storeId, SupportApp.CUSTOM_FIELDS, subject, message,
                storeRepository.findByStoreId(storeId).map(Store::getEffectivePlan).orElse(null), List.of());
    }

    private SupportTicket openTicket(Long storeId, SupportApp app, String subject, String message, PlanType plan,
                                     List<SupportReplyEvent.Attachment> attachments) {
        String normalizedSubject = normalize(subject, "Informe o assunto.", SUBJECT_MAX_LENGTH);
        String normalizedMessage = normalize(message, "Escreva uma mensagem.", MESSAGE_MAX_LENGTH);
        Instant now = Instant.now();

        SupportTicket ticket = new SupportTicket();
        ticket.setStoreId(storeId);
        ticket.setApp(app);
        ticket.setPlanAtOpen(plan);
        ticket.setSubject(normalizedSubject);
        ticket.setStatus(SupportTicketStatus.OPEN);
        ticket.setUpdatedAt(now);
        ticket.setLastMessageAt(now);
        SupportTicket saved = ticketRepository.save(ticket);

        saveMessage(saved.getId(), SupportMessageAuthor.STORE, normalizedMessage, attachments);
        return saved;
    }

    @Transactional
    public void replyFromStore(Long ticketId, Long storeId, String message) {
        replyFromStore(ticketId, storeId, message, List.of());
    }

    @Transactional
    public void replyFromStore(Long ticketId, Long storeId, String message, List<SupportReplyEvent.Attachment> attachments) {
        replyFromStore(ticketId, storeId, SupportApp.CUSTOM_FIELDS, message, attachments);
    }

    @Transactional
    public void replyFromStore(Long ticketId, Long storeId, SupportApp app, String message,
                               List<SupportReplyEvent.Attachment> attachments) {
        SupportTicket ticket = requireStoreTicket(ticketId, storeId, app);
        addReply(ticket, SupportMessageAuthor.STORE, message, attachments);
        Store store = requireTicketStore(ticket);
        notifyDiscord(() -> discord.sendStoreReply(store, ticket), ticket.getId(), "store_reply");
    }

    @Transactional
    public void replyFromSupport(Long ticketId, String message) {
        replyFromSupport(ticketId, message, List.of());
    }

    @Transactional
    public void replyFromSupport(Long ticketId, String message, List<SupportReplyEvent.Attachment> attachments) {
        SupportTicket ticket = requireTicket(ticketId);
        addReply(ticket, SupportMessageAuthor.SUPPORT, message, attachments);
        String recipient = storeRepository.findByStoreId(ticket.getStoreId())
                .map(Store::getStoreEmail).orElse(null);
        events.publishEvent(new SupportReplyEvent(ticket.getId(), recipient, ticket.getSubject(), message.strip(), attachments, ticket.getApp()));
    }

    @Transactional
    public void updateStatus(Long ticketId, SupportTicketStatus status) {
        SupportTicket ticket = requireTicket(ticketId);
        ticket.setStatus(status);
        ticket.setUpdatedAt(Instant.now());
        ticketRepository.save(ticket);
    }

    private void addReply(SupportTicket ticket, SupportMessageAuthor author, String message,
                          List<SupportReplyEvent.Attachment> attachments) {
        if (ticket.getStatus() == SupportTicketStatus.CLOSED) {
            throw new IllegalStateException("Reabra o chamado antes de responder.");
        }
        String normalized = normalize(message, "Escreva uma mensagem.", MESSAGE_MAX_LENGTH);
        saveMessage(ticket.getId(), author, normalized, attachments);
        Instant now = Instant.now();
        ticket.setUpdatedAt(now);
        ticket.setLastMessageAt(now);
        ticketRepository.save(ticket);
    }

    private void saveMessage(Long ticketId, SupportMessageAuthor author, String message,
                             List<SupportReplyEvent.Attachment> attachments) {
        SupportMessage supportMessage = new SupportMessage();
        supportMessage.setTicketId(ticketId);
        supportMessage.setAuthorType(author);
        supportMessage.setMessage(message);
        SupportMessage saved = messageRepository.save(supportMessage);
        for (var file : attachments) {
            attachmentRepository.save(new SupportAttachment(saved, file.filename(), file.bytes()));
        }
    }

    private void notifyDiscord(Runnable action, Long ticketId, String event) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            // Suporte não pode deixar de ser registrado por falha no canal de aviso.
            LOGGER.warn("support.discord_notification_failed ticket_id={} event={} type={}",
                    ticketId, event, ex.getClass().getSimpleName());
        }
    }

    private String normalize(String value, String emptyMessage, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(emptyMessage);
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException("Texto excede o limite de " + maxLength + " caracteres.");
        }
        return normalized;
    }
}
