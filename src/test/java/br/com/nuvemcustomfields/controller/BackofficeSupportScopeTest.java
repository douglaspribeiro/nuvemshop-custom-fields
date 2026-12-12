package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.entity.SupportApp;
import br.com.nuvemcustomfields.entity.SupportTicketStatus;
import br.com.nuvemcustomfields.service.SupportService;
import br.com.nuvemcustomfields.service.SupportService.TicketSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BackofficeSupportScopeTest {
    private static final Operator SUPPORT = new Operator(2, "suporte.nominal", Role.SUPPORT, true, 1);
    private static final TicketSummary OPEN = new TicketSummary(31L, 2L, SupportApp.CUSTOM_FIELDS, "Caneca Azul",
            SupportTicketStatus.OPEN, Instant.EPOCH);

    @Mock SupportService support;
    @InjectMocks BackofficeController controller;

    @Test
    void filteredViewUsesOnlyScopedProjectionAndNeverLoadsGlobalData() {
        var closed = new TicketSummary(32L, 3L, SupportApp.CUSTOM_FIELDS, "Caneca azul",
                SupportTicketStatus.CLOSED, Instant.EPOCH);
        when(support.customFieldTickets()).thenReturn(List.of(OPEN, closed));
        var model = new ExtendedModelMap();

        assertThat(controller.support(SUPPORT, SupportTicketStatus.OPEN, "AZUL", model)).isEqualTo("backoffice/support");
        assertThat(model.get("tickets")).isEqualTo(List.of(OPEN));
        assertThat(model.get("openTickets")).isEqualTo(1L);
        verify(support, never()).allTickets();
        verify(support, never()).openTickets();
    }

    @Test
    void missingOrOtherAppTicketDeniesBeforeLookingUpMessagesAndAttachments() {
        when(support.customFieldTicket(70L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> controller.supportTicket(70L, SUPPORT, new ExtendedModelMap()))
                .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                        assertThat(error.getStatusCode().value()).isEqualTo(404));
        assertThat(controller.downloadSupportAttachment(70L, 90L, SUPPORT).getStatusCode().value()).isEqualTo(404);
        verify(support, never()).messages(70L);
        verify(support, never()).attachment(70L, 90L);
    }

    @Test
    void legitimateReadDoesNotLoadMerchantObjectAndAttachmentMustMatchTicket() {
        when(support.customFieldTicket(31L)).thenReturn(Optional.of(OPEN));
        when(support.attachment(31L, 90L)).thenReturn(Optional.empty());
        var model = new ExtendedModelMap();
        assertThat(controller.supportTicket(31L, SUPPORT, model)).isEqualTo("backoffice/support-ticket");
        assertThat(model).containsEntry("ticket", OPEN).doesNotContainKeys("store", "statuses");
        assertThat(controller.downloadSupportAttachment(31L, 90L, SUPPORT).getStatusCode().value()).isEqualTo(404);
        verify(support).messages(31L);
        verify(support).attachment(31L, 90L);
    }
}
