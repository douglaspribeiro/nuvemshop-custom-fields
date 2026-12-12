package br.com.nuvemcustomfields.payment;

import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EfiScheduledPixGatewayTest {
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
