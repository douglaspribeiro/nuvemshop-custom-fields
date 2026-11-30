package br.com.nuvemcustomfields.payment;

import br.com.nuvemcustomfields.entity.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

@Component
public class EfiScheduledPixGateway implements PaymentGateway {
    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    public static final String PENDING_CONFIRMATION_MESSAGE = "Aguardando confirmação da recorrência Pix pela Efí.";
    private static final Set<String> TERMINAL = Set.of("cancelada", "cancelado", "concluída", "concluida", "expirada");
    private record Recurrence(long storeId, String paymentId, BigDecimal amount, LocalDate firstDebit, String status) {}
    private static final String RECURRENCE_QUERY =
            "select store_id, payment_id, amount, first_debit, status from efi_pix_recurrences where request_id=? and environment=?";
    private static final RowMapper<Recurrence> RECURRENCE_ROW = (rs, i) -> new Recurrence(rs.getLong("store_id"),
            rs.getString("payment_id"), rs.getBigDecimal("amount"), rs.getDate("first_debit").toLocalDate(),
            rs.getString("status"));

    private final EfiRecurringPixClient client;
    private final EfiRecurringPixClient.Settings settings;
    private final JdbcTemplate db;
    private final EfiGateway card;

    public EfiScheduledPixGateway(EfiRecurringPixClient client, EfiRecurringPixClient.Settings settings, JdbcTemplate db, EfiGateway card) {
        this.client = client;
        this.settings = settings;
        this.db = db;
        this.card = card;
    }
    public PaymentProviderType provider() { return PaymentProviderType.EFI_PIX; }
    public boolean configured() { return settings.ready(); }
    public PaymentEnvironment environment() { return Boolean.TRUE.equals(settings.sandbox()) ? PaymentEnvironment.SANDBOX : PaymentEnvironment.PRODUCTION; }
    public boolean supports(Store store) { return card.supports(store) && environment() == card.environment(); }
    public BigDecimal amount(PlanType plan) { return card.amount(plan); }
    public GatewayCheckout createCheckout(Store store, PlanType plan, String reference, String returnUrl) {
        throw new IllegalArgumentException("Selecione o banco para autorizar o Pix agendado.");
    }

    public GatewaySubscription getSubscription(String id) {
        Recurrence local = recurrence(id);
        if (local == null) throw new PaymentGatewayException(PENDING_CONFIRMATION_MESSAGE);
        try {
            JsonNode remote = findRemote(id, local).orElseThrow(
                    () -> new PaymentGatewayException(PENDING_CONFIRMATION_MESSAGE));
            return readSubscription(id, local, remote, true);
        } catch (EfiRecurringPixClient.PaymentNotFound ex) {
            throw new PaymentGatewayException(PENDING_CONFIRMATION_MESSAGE);
        }
    }

    private Recurrence recurrence(String id) {
        return db.query(RECURRENCE_QUERY, RECURRENCE_ROW, id, environment().name()).stream().findFirst().orElse(null);
    }

    private Optional<JsonNode> findRemote(String id, Recurrence local) {
        for (JsonNode remote : client.list(local.firstDebit().minusDays(2), local.firstDebit())) {
            if (id.equals(remote.path("idProprio").asText())) return Optional.of(remote);
        }
        return Optional.empty();
    }

    private GatewaySubscription readSubscription(String id, Recurrence local, JsonNode remote, boolean persist) {
        String paymentId = remote.path("identificadorPagamento").asText("");
        BigDecimal amount = new BigDecimal(remote.required("valor").asText());
        if (paymentId.isBlank() || (local.paymentId() != null && !paymentId.equals(local.paymentId()))
                || amount.compareTo(local.amount()) != 0)
            throw new PaymentGatewayException("Dados da recorrência Pix divergentes.");
        String status = remote.required("status").asText();
        LocalDate latestPaid = null;
        boolean failed = false;
        for (JsonNode debit : remote.path("recorrencias")) {
            String endId = debit.path("endToEndId").asText("");
            if (endId.isBlank()) continue;
            LocalDate date = LocalDate.parse(debit.required("dataOperacao").asText());
            String state = debit.required("status").asText();
            for (JsonNode refund : debit.path("devolucoes"))
                if ("aceito".equals(refund.path("status").asText())) state = "devolvido";
            failed |= Set.of("rejeitado","erro","devolvido").contains(state) && !date.isAfter(LocalDate.now(ZONE));
            if (persist) {
                db.update("insert into efi_pix_debits(request_id,end_to_end_id,operation_date,provider_status) values(?,?,?,?) on duplicate key update provider_status=values(provider_status)",id,endId,date,state);
            }
            if ("aceito".equals(state) && !date.isAfter(LocalDate.now(ZONE)) && (latestPaid == null || date.isAfter(latestPaid))) latestPaid = date;
        }
        if (persist) {
            db.update("update efi_pix_recurrences set payment_id=?,status=? where request_id=? and environment=? and store_id=?",
                    paymentId, status, id, environment().name(), local.storeId());
        }
        Instant end = latestPaid == null ? null : latestPaid.plusMonths(1).atStartOfDay(ZONE).toInstant();
        if ("ativa".equals(status) && latestPaid == null && !failed) {
            return new GatewaySubscription(id,null,id,"authorized","BRL",amount,
                    local.firstDebit().atStartOfDay(ZONE).toInstant());
        }
        String mapped = TERMINAL.contains(status) ? "canceled" : end == null ? (failed ? "paused" : "pending") : Instant.now().isBefore(end) ? "active" : "paused";
        return new GatewaySubscription(id,null,id,mapped,"BRL",amount,end);
    }
    public Optional<String> requestIdForPayment(String paymentId) {
        return db.query("select request_id from efi_pix_recurrences where environment=? and payment_id=?",
                (rs, i) -> rs.getString("request_id"), environment().name(), paymentId).stream().findFirst();
    }

    public Optional<GatewayInvoice> getLatestInvoice(String id) {
        return db.query("select end_to_end_id from efi_pix_debits where request_id=? and provider_status='aceito' and operation_date<=? order by operation_date desc limit 1",
                (rs,i) -> new GatewayInvoice(rs.getString(1),id,rs.getString(1),"paid"),id,LocalDate.now(ZONE)).stream().findFirst();
    }
    public void cancel(String id) {
        String remote = db.queryForObject("select payment_id from efi_pix_recurrences where request_id=? and environment=?", String.class,id,environment().name());
        if (remote == null) throw new PaymentGatewayException("Aguardando identificação da recorrência Pix.");
        client.cancel(remote);
    }
    public void cancelCheckout(String id) { cancel(id); }
    public GatewayInvoice getInvoice(String id) { throw new UnsupportedOperationException(); }
    public GatewayNotification verifyNotification(String body,String signature,String requestId,String dataId) { throw new UnsupportedOperationException(); }

    /**
     * Checks Efí before closing an unconfirmed Pix recurrence. A provider failure leaves the
     * original attempt available for reconciliation or retry.
     */
    public Optional<GatewaySubscription> closePending(long storeId, String requestId, String targetLocalStatus, boolean oldAttempt) {
        Recurrence local = db.query(RECURRENCE_QUERY + " and store_id=?", RECURRENCE_ROW,
                requestId, environment().name(), storeId).stream().findFirst().orElse(null);
        if (local == null) {
            throw new PaymentGatewayException("A tentativa Pix ainda precisa ser conciliada.");
        }
        Optional<JsonNode> found;
        try {
            found = findRemote(requestId, local);
        } catch (EfiRecurringPixClient.PaymentNotFound ex) {
            found = Optional.empty();
        }

        String paymentId = local.paymentId();
        boolean awaitingConsent = Set.of("pendente", "reenvio").contains(local.status());
        if (found.isPresent()) {
            JsonNode remote = found.get();
            JsonNode debits = remote.path("recorrencias");
            if (remote.hasNonNull("recorrencias") && !debits.isArray()) {
                throw new PaymentGatewayException("Dados da recorrência Pix inválidos.");
            }
            String status = remote.path("status").asText();
            GatewaySubscription verified;
            try {
                verified = readSubscription(requestId, local, remote, false);
            } catch (IllegalArgumentException | DateTimeException ex) {
                throw new PaymentGatewayException("Dados da recorrência Pix inválidos.", ex);
            }
            if (TERMINAL.contains(status) || "ativa".equals(status) || "active".equals(verified.status())) {
                return Optional.of(readSubscription(requestId, local, remote, true));
            }
            if (!awaitingConsent || !"pendente".equals(status) || !"pending".equals(verified.status())
                    || !debits.isEmpty()) {
                throw new PaymentGatewayException("A tentativa Pix ainda precisa ser conciliada.");
            }
            paymentId = remote.path("identificadorPagamento").asText();
        } else if (!awaitingConsent || (paymentId == null && !oldAttempt)) {
            throw new PaymentGatewayException(PENDING_CONFIRMATION_MESSAGE);
        }

        if (paymentId != null) {
            try {
                JsonNode cancelled = client.cancel(paymentId);
                if (cancelled == null || !paymentId.equals(cancelled.path("identificadorPagamento").asText())
                        || !Set.of("cancelado", "cancelada").contains(cancelled.path("status").asText())
                        || cancelled.hasNonNull("recorrencias")
                            && (!cancelled.path("recorrencias").isArray() || !cancelled.path("recorrencias").isEmpty())) {
                    throw new PaymentGatewayException("A Efí não confirmou o cancelamento da tentativa Pix.");
                }
            } catch (EfiRecurringPixClient.PaymentNotFound ignored) {
                // A Efí confirmou que o pagamento identificado não existe.
            }
        }
        int updated = db.update("update efi_pix_recurrences set status=? where request_id=? and environment=? and store_id=? and status in ('pendente','reenvio')",
                targetLocalStatus, requestId, environment().name(), storeId);
        if (updated != 1) throw new PaymentGatewayException("A tentativa Pix foi atualizada. Confira o status da assinatura.");
        return Optional.empty();
    }
}
