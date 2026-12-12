package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.service.BackofficeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class BackofficeFlagAuditTest {
    private static final Operator ADMIN = new Operator(1, "admin.nominal", Role.ADMIN, true, 1);
    private static final String ACTION = "POST BackofficeController.saveFlag";

    @Mock OperatorAccounts accounts;
    @Mock BackofficeService backofficeService;
    @InjectMocks BackofficeController controller;

    private MockMvc mvc;
    private MockHttpSession session;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(controller).addInterceptors(new BackofficeSessionInterceptor(accounts)).build();
        session = new MockHttpSession();
        BackofficeSessionInterceptor.establish(session, ADMIN, Instant.now());
        when(accounts.current(ADMIN.id())).thenReturn(ADMIN);
    }

    @Test
    void successfulChangeAuditsStoredKeyWithoutDescriptionOrSubmittedWhitespace() throws Exception {
        when(backofficeService.saveFlag("  scheduled_pix  ", true, "descrição sintética"))
                .thenReturn("SCHEDULED_PIX");

        mvc.perform(post("/backoffice/flags").session(session).header("Origin", "http://localhost")
                .param("key", "  scheduled_pix  ").param("enabled", "true").param("description", "descrição sintética"))
                .andExpect(redirectedUrl("/backoffice/flags"));

        verify(accounts).audit(ADMIN.id(), ACTION, "flag:scheduled_pix", "STARTED");
        verify(accounts).audit(ADMIN.id(), ACTION, "flag:SCHEDULED_PIX", "COMPLETED");
    }

    @Test
    void rejectedUnusableKeyDoesNotEnterTheAuditTarget() throws Exception {
        String invalid = "X".repeat(121);
        when(backofficeService.saveFlag(invalid, false, null)).thenThrow(new IllegalArgumentException());

        mvc.perform(post("/backoffice/flags").session(session).header("Origin", "http://localhost")
                .param("key", invalid)).andExpect(status().isBadRequest());

        verify(accounts).audit(ADMIN.id(), ACTION, null, "STARTED");
        verify(accounts).audit(ADMIN.id(), ACTION, null, "REJECTED");
    }
}
