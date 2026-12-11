package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.service.ExternalMercadoPagoLinkService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class BackofficeExternalMercadoPagoControllerTest {
    private static final long STORE_ID = LocalHomologationGuard.STORE_ID;
    private static final String CONTRACT = ExternalMercadoPagoLinkService.DEMO_CONTRACT_ID;
    private static final Operator OPERATOR = new Operator(1, "operador", Role.ADMIN, true, 1);
    private final ExternalMercadoPagoLinkService links = mock(ExternalMercadoPagoLinkService.class);
    private final BackofficeExternalMercadoPagoController controller = new BackofficeExternalMercadoPagoController(
            links);

    @Test
    void previewIssuesSessionTokenAndAuditUsesAuthenticatedBackofficeOperator() {
        var session = new MockHttpSession();
        var response = new MockHttpServletResponse();
        var model = new ExtendedModelMap();
        var preview = new ExternalMercadoPagoLinkService.Preview(STORE_ID, "Loja fictícia", PlanType.FREE, null, null, null);
        when(links.preview(STORE_ID, CONTRACT)).thenReturn(preview);
        when(links.link(STORE_ID, CONTRACT, "operador")).thenReturn(ExternalMercadoPagoLinkService.Result.LINKED);
        when(links.unlink(STORE_ID, CONTRACT, "operador")).thenReturn(ExternalMercadoPagoLinkService.Result.UNLINKED);

        assertThat(controller.preview(CONTRACT, session, response, model)).isEqualTo("backoffice/external-mercado-pago");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(model.get("preview")).isSameAs(preview);
        var token = (UUID) model.get("formToken");
        assertThat(token).isNotNull();
        var flash = new RedirectAttributesModelMap();
        assertThat(controller.link(CONTRACT, token, session, OPERATOR, flash)).isEqualTo("redirect:/backoffice/nc-41/mercado-pago");
        assertThat(flash.getFlashAttributes().get("message")).isEqualTo("Vínculo fictício registrado.");
        controller.unlink(CONTRACT, token, session, OPERATOR, flash);
        verify(links).link(STORE_ID, CONTRACT, "operador");
        verify(links).unlink(STORE_ID, CONTRACT, "operador");
    }

    @Test
    void missingSessionTokenCannotLinkOrUnlink() {
        var session = new MockHttpSession();
        var token = UUID.randomUUID();
        var flash = new RedirectAttributesModelMap();
        assertThatThrownBy(() -> controller.link(CONTRACT, token, session, OPERATOR, flash))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> controller.unlink(CONTRACT, token, session, OPERATOR, flash))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(links);
    }
}
