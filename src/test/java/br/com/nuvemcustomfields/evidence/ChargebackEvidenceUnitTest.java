package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Filter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Gap;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.InvalidFilter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidenceService.Result;
import br.com.nuvemcustomfields.i18n.Messages;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChargebackEvidenceUnitTest {
    private static final LocalDate FROM = LocalDate.of(2026, 8, 1);
    private static final PaymentProviderType PROVIDER = PaymentProviderType.values()[0];

    private final ChargebackEvidenceService service = mock(ChargebackEvidenceService.class);
    private final ChargebackEvidenceController controller =
            new ChargebackEvidenceController(service, mock(Messages.class));

    @Test
    void deniesAnonymousSessionsAndStoreMode() {
        var session = new MockHttpSession();
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();

        assertThatThrownBy(() -> controller.prepare(session, response, model))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        session.setAttribute(BackofficeSessionInterceptor.SESSION_KEY, true);
        session.setAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY, true);
        assertThatThrownBy(() -> controller.prepare(session, response, model))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(service);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");

        session.removeAttribute(BackofficeSessionInterceptor.STORE_MODE_SESSION_KEY);
        controller.prepare(session, response, model);
        assertThat(model.get("providers")).isEqualTo(PaymentProviderType.values());
    }

    @Test
    void appliesInclusiveDateLimitAndRejectsInvalidScopeBeforeQuerying() {
        assertThat(new Filter(123, PROVIDER, "charge-1", FROM, FROM.plusDays(92)).storeId()).isEqualTo(123L);
        assertThatThrownBy(() -> new Filter(123, PROVIDER, "charge-1", FROM, FROM.plusDays(93)))
                .isInstanceOf(InvalidFilter.class).hasMessage("dates");
        assertThatThrownBy(() -> new Filter(123, PROVIDER, "charge-1", FROM, FROM.minusDays(1)))
                .isInstanceOf(InvalidFilter.class).hasMessage("dates");
        assertThatThrownBy(() -> controller.search("123", PROVIDER.name(), "charge-1",
                "2026-02-30", FROM.toString(), new ExtendedModelMap()))
                .isInstanceOf(InvalidFilter.class).hasMessage("dates");
        assertThatThrownBy(() -> new Filter(0, PROVIDER, "charge-1", FROM, FROM))
                .isInstanceOf(InvalidFilter.class).hasMessage("filter");
        assertThatThrownBy(() -> new Filter(123, PROVIDER, "1234-5678-9123-4567", FROM, FROM))
                .isInstanceOf(InvalidFilter.class).hasMessage("filter");
        verifyNoInteractions(service);
    }

    @Test
    void exportsOnlyTheRequestedScopeAndCarriesEvidenceGaps() {
        var filter = new Filter(123, PROVIDER, "charge-1", FROM, FROM);
        var result = new Result(List.of(), List.of(Gap.ACCEPTANCE, Gap.NO_FINANCE), List.of());
        when(service.find(filter)).thenReturn(result);

        var response = controller.export("123", PROVIDER.name(), "charge-1", FROM.toString(), FROM.toString());

        verify(service).find(filter);
        assertThat(response.getHeaders().getFirst("Content-Disposition")).startsWith("attachment;");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        var body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.storeId()).isEqualTo(123L);
        assertThat(body.provider()).isEqualTo(PROVIDER);
        assertThat(body.from()).isEqualTo(FROM);
        assertThat(body.to()).isEqualTo(FROM);
        assertThat(body.timeZone()).isEqualTo("UTC");
        assertThat(body.evidence()).isEqualTo(result);
        assertThat(body.gaps()).extracting(ChargebackEvidenceController.Label::code)
                .containsExactly("ACCEPTANCE", "NO_FINANCE");
    }
}
