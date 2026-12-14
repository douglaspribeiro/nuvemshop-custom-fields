package br.com.nuvemcustomfields.payment;

import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EfiScheduledPixGatewayTest {
    private static final String ENVIRONMENT = PaymentEnvironment.SANDBOX.name();
    private static final String REFERENCE = "pix-a";
    private static final String PAYMENT_ID = "urn:efi:test";
    private final EfiRecurringPixClient client = mock(EfiRecurringPixClient.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final EfiScheduledPixGateway gateway = new EfiScheduledPixGateway(client,
            new EfiRecurringPixClient.Settings(true, "id", "secret", "cert", "key", "1234567", true), db,
            mock(EfiGateway.class));

    @Test
    void missingStoreBoundRecurrenceDoesNotContactProvider() {
        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "cancelada", false))
                .isInstanceOf(PaymentGatewayException.class);
        verify(db).query(contains("and store_id=?"), any(RowMapper.class), eq(REFERENCE), eq(ENVIRONMENT), eq(12L));
        verifyNoInteractions(client);
        verifyNoMoreInteractions(db);
    }

    @Test
    void cancelsOnlyWhenProviderConfirmsExpectedPaymentAndBoundUpdateSucceeds() throws Exception {
        stubPendingRecurrence(PAYMENT_ID);
        when(client.cancel(PAYMENT_ID)).thenReturn(mapper.createObjectNode()
                .put("identificadorPagamento", PAYMENT_ID).put("status", "cancelada"));
        when(db.update(contains("and store_id=?"), eq("cancelada"), eq(REFERENCE), eq(ENVIRONMENT), eq(12L)))
                .thenReturn(1);
        assertThat(gateway.closePending(12L, REFERENCE, "cancelada", false)).isEmpty();
        verify(db).update(contains("status in ('pendente','reenvio')"), eq("cancelada"),
                eq(REFERENCE), eq(ENVIRONMENT), eq(12L));
        when(db.update(contains("and store_id=?"), eq("cancelada"), eq(REFERENCE), eq(ENVIRONMENT), eq(12L)))
                .thenReturn(0);
        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "cancelada", false))
                .isInstanceOf(PaymentGatewayException.class);
    }

    @Test
    void preservesPendingAttemptWhenCancelResponseIsContradictoryOrUnavailable() throws Exception {
        stubPendingRecurrence(PAYMENT_ID);
        var contradictory = mapper.createObjectNode().put("identificadorPagamento", PAYMENT_ID).put("status", "cancelada");
        contradictory.putArray("recorrencias").addObject().put("status", "aceito");
        when(client.cancel(PAYMENT_ID)).thenReturn(contradictory)
                .thenThrow(new PaymentGatewayException("unavailable"));

        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "cancelada", false))
                .isInstanceOf(PaymentGatewayException.class);
        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "cancelada", false))
                .isInstanceOf(PaymentGatewayException.class);
        verify(db, never()).update(anyString(), any(), any(), any(), any());
    }

    @Test
    void invalidRemoteRecurrenceRequiresReconciliationWithoutCancellation() throws Exception {
        stubPendingRecurrence(PAYMENT_ID);
        var remote = mapper.createArrayNode();
        remote.addObject().put("idProprio", REFERENCE)
                .put("identificadorPagamento", PAYMENT_ID).put("valor", "invalid").put("status", "pendente");
        when(client.list(any(), any())).thenReturn(remote);
        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "cancelada", false))
                .isInstanceOf(PaymentGatewayException.class);
        verify(client, never()).cancel(anyString());
        verify(db, never()).update(anyString(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"inválido\"", "42", "false", "{}"})
    void rejectsNonArrayDebitsWithoutCancellingOrUpdatingPendingAttempt(String field) throws Exception {
        stubPendingRecurrence(PAYMENT_ID);
        var remote = mapper.createArrayNode();
        remote.addObject().put("idProprio", REFERENCE)
                .put("identificadorPagamento", PAYMENT_ID).put("valor", "10.00").put("status", "pendente")
                .set("recorrencias", mapper.readTree(field));
        when(client.list(any(), any())).thenReturn(remote);

        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "cancelada", false))
                .isInstanceOf(PaymentGatewayException.class);

        verify(client, never()).cancel(anyString());
        verify(db).query(contains("and store_id=?"), any(RowMapper.class), eq(REFERENCE), eq(ENVIRONMENT), eq(12L));
        verifyNoMoreInteractions(db);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ativa", "cancelada"})
    void reconcilesRemoteAuthorizationPaymentOrTerminalStatusWithoutRequestingCancellation(String status) throws Exception {
        stubPendingRecurrence(PAYMENT_ID);
        var remote = mapper.createArrayNode();
        var contract = remote.addObject().put("idProprio", REFERENCE)
                .put("identificadorPagamento", PAYMENT_ID).put("valor", "10.00").put("status", status);
        when(client.list(any(), any())).thenReturn(remote);
        assertThat(gateway.closePending(12L, REFERENCE, "cancelada", false).orElseThrow().status())
                .isEqualTo(status.equals("ativa") ? "authorized" : "canceled");
        if (status.equals("ativa")) {
            contract.putArray("recorrencias").addObject().put("endToEndId", "payment")
                    .put("dataOperacao", LocalDate.now(EfiScheduledPixGateway.ZONE).toString()).put("status", "aceito");
            assertThat(gateway.closePending(12L, REFERENCE, "cancelada", false).orElseThrow().status())
                    .isEqualTo("active");
        }
        verify(client, never()).cancel(anyString());
    }

    @Test
    void distinguishesProviderConfirmedAbsenceAndRequiresAgeForUnknownPaymentId() throws Exception {
        stubPendingRecurrence(PAYMENT_ID);
        when(client.cancel(PAYMENT_ID)).thenThrow(new EfiRecurringPixClient.PaymentNotFound());
        when(db.update(contains("and store_id=?"), eq("cancelada"), eq(REFERENCE), eq(ENVIRONMENT), eq(12L)))
                .thenReturn(1);
        assertThat(gateway.closePending(12L, REFERENCE, "cancelada", false)).isEmpty();

        stubPendingRecurrence(null);
        assertThatThrownBy(() -> gateway.closePending(12L, REFERENCE, "expirada", false))
                .isInstanceOf(PaymentGatewayException.class);
        when(db.update(contains("and store_id=?"), eq("expirada"), eq(REFERENCE), eq(ENVIRONMENT), eq(12L)))
                .thenReturn(1);
        assertThat(gateway.closePending(12L, REFERENCE, "expirada", true)).isEmpty();
        verify(client).cancel(PAYMENT_ID);
    }

    private void stubPendingRecurrence(String paymentId) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("store_id")).thenReturn(12L);
        when(row.getString("payment_id")).thenReturn(paymentId);
        when(row.getString("status")).thenReturn("pendente");
        when(row.getBigDecimal("amount")).thenReturn(BigDecimal.TEN);
        when(row.getDate("first_debit")).thenReturn(java.sql.Date.valueOf(LocalDate.now(EfiScheduledPixGateway.ZONE)));
        when(db.query(contains("and store_id=?"), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(),
                eq(REFERENCE), eq(ENVIRONMENT), eq(12L)))
                .thenAnswer(invocation -> List.of(invocation.<RowMapper<Object>>getArgument(1).mapRow(row, 0)));
        when(client.list(any(), any())).thenReturn(mapper.createArrayNode());
    }

    @Test void consentAloneIsPendingAndConfirmedDebitPaysOneMonth() throws Exception {
        var client=mock(EfiRecurringPixClient.class);
        var db=mock(JdbcTemplate.class);
        var gateway=new EfiScheduledPixGateway(client,new EfiRecurringPixClient.Settings(true,"id","secret","cert","key","1234567",true),db,mock(EfiGateway.class));
        LocalDate today=LocalDate.now(EfiScheduledPixGateway.ZONE);
        var row = mock(ResultSet.class);
        when(row.getString("payment_id")).thenReturn("urn:efi:test");
        when(row.getString("status")).thenReturn("ativa");
        when(row.getBigDecimal("amount")).thenReturn(BigDecimal.TEN);
        when(row.getDate("first_debit")).thenReturn(java.sql.Date.valueOf(today));
        when(db.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(),
                eq("reference"), eq(PaymentEnvironment.SANDBOX.name())))
                .thenAnswer(invocation -> List.of(invocation.<RowMapper<Object>>getArgument(1).mapRow(row, 0)));
        var json=new ObjectMapper().createArrayNode();
        var contract=json.addObject().put("idProprio","reference").put("identificadorPagamento","urn:efi:test")
                .put("valor","10.00").put("status","ativa");
        var debit=contract.putArray("recorrencias").addObject().put("endToEndId","payment")
                .put("dataOperacao",today.toString()).put("status","pendente");
        when(client.list(any(),any())).thenReturn(json);
        assertThat(gateway.getSubscription("reference").status()).isEqualTo("authorized");
        debit.put("status","aceito");
        var paid=gateway.getSubscription("reference");
        assertThat(paid.status()).isEqualTo("active");
        assertThat(paid.nextPaymentAt()).isEqualTo(today.plusMonths(1).atStartOfDay(EfiScheduledPixGateway.ZONE).toInstant());
        contract.put("valor","0.01");
        assertThatThrownBy(()->gateway.getSubscription("reference")).isInstanceOf(PaymentGatewayException.class);
    }
}
