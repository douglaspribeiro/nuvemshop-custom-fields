package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.finance.FinancialLedger;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Filter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Gap;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.InvalidFilter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidenceService.Result;
import br.com.nuvemcustomfields.i18n.Messages;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChargebackEvidenceUnitTest {
    private static final LocalDate FROM = LocalDate.of(2026, 8, 1);
    private static final PaymentProviderType PROVIDER = PaymentProviderType.values()[0];

    private static final PaymentEnvironment ENVIRONMENT = PaymentEnvironment.PRODUCTION;

    private static final Operator ADMIN = new Operator(1, "admin", Role.ADMIN, true, 1);
    private final ChargebackEvidenceService service = mock(ChargebackEvidenceService.class);
    private final ChargebackEvidenceController controller =
            new ChargebackEvidenceController(service, mock(Messages.class));

    @Test
    void deniesAnonymousSessionsSupportOperatorsAndStoreMode() {
        var session = new MockHttpSession();
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();

        assertThatThrownBy(() -> controller.prepare(null, session, response, model))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        var support = new Operator(2, "suporte", Role.SUPPORT, true, 1);
        assertThatThrownBy(() -> controller.prepare(support, session, response, model))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        session.setAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY, true);
        assertThatThrownBy(() -> controller.prepare(ADMIN, session, response, model))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(service);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");

        session.removeAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY);
        controller.prepare(ADMIN, session, response, model);
        assertThat(model.get("providers")).isEqualTo(PaymentProviderType.values());
    }

    @Test
    void appliesInclusiveDateLimitAndRejectsInvalidScopeBeforeQuerying() {
        assertThat(new Filter(123, PROVIDER, ENVIRONMENT, "charge-1", FROM, FROM.plusDays(92)).storeId()).isEqualTo(123L);
        assertThatThrownBy(() -> new Filter(123, PROVIDER, ENVIRONMENT, "charge-1", FROM, FROM.plusDays(93)))
                .isInstanceOf(InvalidFilter.class).hasMessage("dates");
        assertThatThrownBy(() -> new Filter(123, PROVIDER, ENVIRONMENT, "charge-1", FROM, FROM.minusDays(1)))
                .isInstanceOf(InvalidFilter.class).hasMessage("dates");
        assertThatThrownBy(() -> controller.search("123", PROVIDER.name(), ENVIRONMENT.name(), "charge-1",
                "2026-02-30", FROM.toString(), new ExtendedModelMap()))
                .isInstanceOf(InvalidFilter.class).hasMessage("dates");
        assertThatThrownBy(() -> new Filter(0, PROVIDER, ENVIRONMENT, "charge-1", FROM, FROM))
                .isInstanceOf(InvalidFilter.class).hasMessage("filter");
        assertThatThrownBy(() -> new Filter(123, PROVIDER, ENVIRONMENT, "1234-5678-9123-4567", FROM, FROM))
                .isInstanceOf(InvalidFilter.class).hasMessage("filter");
        assertThatThrownBy(() -> controller.search("123", PROVIDER.name(), "", "charge-1",
                FROM.toString(), FROM.toString(), new ExtendedModelMap()))
                .isInstanceOf(InvalidFilter.class).hasMessage("filter");
        verifyNoInteractions(service);
    }

    @Test
    void exportsOnlyTheRequestedScopeAndCarriesEvidenceGaps() {
        var filter = new Filter(123, PROVIDER, ENVIRONMENT, "charge-1", FROM, FROM);
        var result = new Result(List.of(), List.of(Gap.ACCEPTANCE, Gap.NO_FINANCE, Gap.COMMUNICATION_ENVIRONMENT_UNKNOWN), List.of());
        when(service.find(filter)).thenReturn(result);

        var response = controller.export("123", PROVIDER.name(), ENVIRONMENT.name(), "charge-1", FROM.toString(), FROM.toString());

        verify(service).find(filter);
        assertThat(response.getHeaders().getFirst("Content-Disposition")).startsWith("attachment;");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        var body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.storeId()).isEqualTo(123L);
        assertThat(body.provider()).isEqualTo(PROVIDER);
        assertThat(body.environment()).isEqualTo(ENVIRONMENT);
        assertThat(body.chargeReferenceSha256()).isEqualTo(FinancialLedger.hash("charge-1"));
        var otherCharge = new Filter(123, PROVIDER, ENVIRONMENT, "charge-2", FROM, FROM);
        when(service.find(otherCharge)).thenReturn(result);
        var otherExport = controller.export("123", PROVIDER.name(), ENVIRONMENT.name(), "charge-2",
                FROM.toString(), FROM.toString()).getBody();
        assertThat(otherExport.chargeReferenceSha256()).isNotEqualTo(body.chargeReferenceSha256());
        assertThat(body.from()).isEqualTo(FROM);
        assertThat(body.to()).isEqualTo(FROM);
        assertThat(body.timeZone()).isEqualTo("UTC");
        assertThat(body.evidence()).isEqualTo(result);
        assertThat(body.gaps()).extracting(ChargebackEvidenceController.Label::code)
                .containsExactly("ACCEPTANCE", "NO_FINANCE", "COMMUNICATION_ENVIRONMENT_UNKNOWN");
    }
    @Test
    @SuppressWarnings("unchecked")
    void scopesChargeSourcesByEnvironmentAndReportsUnscopedCommunicationsAsAGap() {
        var entities = mock(EntityManager.class);
        var jdbc = mock(JdbcTemplate.class);
        TypedQuery<Object[]> query = mock(TypedQuery.class, RETURNS_SELF);
        when(entities.createQuery(any(String.class), eq(Object[].class))).thenReturn(query);
        var reports = new ChargebackEvidenceService(entities, jdbc, mock(FinancialLedger.class));
        var from = Timestamp.from(FROM.atStartOfDay().toInstant(ZoneOffset.UTC));
        var end = Timestamp.from(FROM.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
        String fingerprint = FinancialLedger.hash("charge-1");

        var result = reports.find(new Filter(123, PROVIDER, PaymentEnvironment.SANDBOX, "charge-1", FROM, FROM));

        verify(entities).createQuery(contains("e.providerEnvironment = :environment"), eq(Object[].class));
        verify(query).setParameter("environment", PaymentEnvironment.SANDBOX);
        verify(jdbc).query(contains("e.environment = ?"), any(RowMapper.class),
                eq(PROVIDER.name()), eq("SANDBOX"), eq("123"), eq(FROM), eq(FROM), eq(from), eq(end),
                eq(fingerprint), eq("123"), eq(fingerprint), eq(201));
        assertThat(result.rows()).isEmpty();
        assertThat(result.gaps()).contains(Gap.COMMUNICATION_ENVIRONMENT_UNKNOWN);
    }

}
