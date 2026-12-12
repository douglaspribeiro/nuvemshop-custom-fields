package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentNotificationOutbox;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentWebhookEvent;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.RenewalFailureEmail;
import br.com.nuvemcustomfields.entity.StoreOrderSales;
import br.com.nuvemcustomfields.entity.UserJourneyAudit;
import br.com.nuvemcustomfields.finance.FinancialEntry;
import br.com.nuvemcustomfields.finance.FinancialLedger;
import br.com.nuvemcustomfields.repository.PaymentNotificationOutboxRepository;
import br.com.nuvemcustomfields.repository.PaymentWebhookEventRepository;
import br.com.nuvemcustomfields.repository.RenewalFailureEmailRepository;
import br.com.nuvemcustomfields.repository.StoreOrderSalesRepository;
import br.com.nuvemcustomfields.repository.UserJourneyAuditRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

import static br.com.nuvemcustomfields.BackofficeTestSession.backofficeAdmin;
import static br.com.nuvemcustomfields.BackofficeTestSession.testOperatorAccounts;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Certainty.CONFIRMED;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Stage.ADJUSTMENT;
import static br.com.nuvemcustomfields.finance.FinancialEntry.Stage.PAYMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "payments.finance.initial-delay-ms=3600000")
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ChargebackEvidencePageTest {
    private static final String PAGE = "/backoffice/reports/chargeback-evidence";
    private static final String EXPORT = PAGE + "/export.json";
    private static final Locale PT = Locale.forLanguageTag("pt-BR");
    private static final Locale ES = Locale.forLanguageTag("es-AR");
    private static final Instant START = Instant.parse("2026-10-04T00:00:00Z");
    private static final Instant END = Instant.parse("2026-10-06T00:00:00Z");

    @Autowired MockMvc mvc;
    @TestBean(methodName = "operatorAccountsFixture") OperatorAccounts operatorAccounts;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired FinancialLedger ledger;
    @Autowired PaymentWebhookEventRepository webhooks;
    @Autowired PaymentNotificationOutboxRepository notifications;
    @Autowired RenewalFailureEmailRepository emails;
    @Autowired UserJourneyAuditRepository audits;
    @Autowired StoreOrderSalesRepository orders;

    @BeforeAll
    void schema() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V90__financial_agenda.sql")).execute(dataSource);
        // H2 MySQL mode lacks these functions. Run the production SQL with MySQL-compatible test functions.
        jdbc.execute("create alias if not exists JSON_EXTRACT for 'br.com.nuvemcustomfields.evidence.ChargebackEvidencePageTest.jsonExtract'");
        jdbc.execute("create alias if not exists JSON_UNQUOTE for 'br.com.nuvemcustomfields.evidence.ChargebackEvidencePageTest.jsonUnquote'");
        jdbc.execute("create alias if not exists SHA2 for 'br.com.nuvemcustomfields.evidence.ChargebackEvidencePageTest.sha2'");
    }

    @Test
    void requiresBackofficeForPageLookupAndExport() throws Exception {
        mvc.perform(get(PAGE)).andExpect(redirectedUrl("/backoffice/login"));
        var merchant = new MockHttpSession();
        merchant.setAttribute(br.com.nuvemcustomfields.config.AdminSessionInterceptor.STORE_SESSION_KEY, 341L);
        mvc.perform(post(PAGE).session(merchant)).andExpect(redirectedUrl("/backoffice/login"));
        mvc.perform(post(EXPORT).session(merchant)).andExpect(redirectedUrl("/backoffice/login"));

        var actingAsStore = operator();
        BackofficeSessionInterceptor.enterStoreMode(actingAsStore, 341L);
        mvc.perform(post(EXPORT).header("Origin", "http://localhost").session(actingAsStore)).andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "no-store"));

        mvc.perform(get(PAGE).session(operator()).locale(ES))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Evidencias del cobro")))
                .andExpect(content().string(containsString("lang=\"es")));
    }

    @Test
    void rendersAndExportsOnlyMatchedEvidenceWithSourcesAndGaps() throws Exception {
        long store = 341L;
        var payment = finance(store, "pay_42", null, PAYMENT, null, LocalDate.parse("2026-09-04"), "paid");
        var refund = finance(store, "refund_42", payment.key(), ADJUSTMENT, null, LocalDate.parse("2026-10-05"), "refund");
        var foreignRefund = finance(342L, "foreign-refund", payment.key(), ADJUSTMENT, null, LocalDate.parse("2026-10-05"), "refund");
        var foreignPayment = finance(343L, "foreign-payment", null, PAYMENT, null, LocalDate.parse("2026-09-04"), "paid");
        var wrongParent = finance(store, "wrong-parent", foreignPayment.key(), ADJUSTMENT, null, LocalDate.parse("2026-10-05"), "refund");
        var direct = finance(store, "pay_42", null, PAYMENT, PaymentEnvironment.SANDBOX, LocalDate.parse("2026-10-04"), "paid");
        var wrongCase = finance(store, "PAY_42", null, PAYMENT, null, LocalDate.parse("2026-10-04"), "paid");

        webhook(store, "pay_42", START);
        webhook(store, "pay_42", END);
        webhook(store, "PAY_42", START);
        webhook(342L, "pay_42", START);
        var queued = new PaymentNotificationOutbox();
        queued.setStoreId(store);
        queued.setProvider(PaymentProviderType.EFI);
        queued.setPaymentId("notification-payment");
        queued.setChargeId("pay_42");
        queued.setStoreName("private merchant name");
        queued.setPlan(PlanType.PREMIUM);
        queued.setCurrency("BRL");
        queued.setAmountValue(BigDecimal.valueOf(29.99));
        notifications.save(queued);
        jdbc.update("update payment_notification_outbox set created_at = ? where id = ?",
                java.sql.Timestamp.from(START), queued.getId());
        var email = new RenewalFailureEmail();
        email.setStoreId(store);
        email.setProvider(PaymentProviderType.EFI);
        email.setPaymentId("pay_42");
        email.setSubscriptionId("private subscription id");
        email.finish(RenewalFailureEmail.State.SENT);
        emails.save(email);
        jdbc.update("update renewal_failure_emails set completed_at = ? where id = ?",
                java.sql.Timestamp.from(START.plusSeconds(60)), email.getId());
        audit(store, START, "OPERATOR");
        audit(342L, START, "MERCHANT");
        orders.save(new StoreOrderSales(store, 77001L, 3, 2, END.minusSeconds(1), null));
        orders.save(new StoreOrderSales(store, 77002L, 3, 0, START, null));
        orders.save(new StoreOrderSales(342L, 77999L, 3, 2, START, null));

        mvc.perform(request(PAGE, store, "pay_42").locale(PT)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Pedidos personalizados sincronizados")))
                .andExpect(content().string(containsString("Itens personalizados (2)")))
                .andExpect(content().string(containsString("Lacunas da consulta")));
        var body = mvc.perform(request(EXPORT, store, "pay_42").locale(ES))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=chargeback-evidence.json"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(jsonPath("$.evidence.rows.length()").value(4))
                .andExpect(jsonPath("$.evidence.gaps").isArray())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body).contains(refund.key(), "PRODUCTION", "77001", "OPERATOR", "COMMUNICATION_ENVIRONMENT_UNKNOWN", "aceptación expresa")
                .doesNotContain(direct.key(), "SANDBOX", "SENT", foreignRefund.key(), wrongParent.key(), wrongCase.key(), payment.key(), "77002", "77999",
                        "private merchant name", "private subscription id", "secret-canary", "pay_42", "MERCHANT\"");
    }

    @Test
    void validatesDateWindowReferencesAndPerSourceLimit() throws Exception {
        mvc.perform(request(PAGE, 345, "pay_empty").locale(ES))
                .andExpect(status().isOk()).andExpect(content().string(containsString("No se encontraron registros")));
        mvc.perform(post(PAGE).header("Origin", "http://localhost").session(operator()).param("storeId", "345").param("provider", "EFI").param("environment", "PRODUCTION")
                        .param("charge", "pay_empty").param("from", "2026-02-30").param("to", "2026-10-04"))
                .andExpect(status().isBadRequest()).andExpect(content().string(containsString("até 93 dias")));
        mvc.perform(post(EXPORT).header("Origin", "http://localhost").session(operator()).param("storeId", "345").param("provider", "EFI").param("environment", "PRODUCTION")
                        .param("charge", "pay_empty").param("from", "2026-01-01").param("to", "2026-04-04"))
                .andExpect(status().isBadRequest());
        mvc.perform(request(EXPORT, 345, "4111-1111-1111-1111")).andExpect(status().isBadRequest());
        mvc.perform(request(EXPORT, 0, "p1")).andExpect(status().isBadRequest());

        for (long i = 1; i <= 201; i++) {
            orders.save(new StoreOrderSales(345L, i, 1, 1, START.plusSeconds(i), null));
        }

        mvc.perform(request(EXPORT, 345, "pay_empty")).andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence.rows.length()").value(200))
                .andExpect(jsonPath("$.evidence.rows[0].recordId").value("201"))
                .andExpect(jsonPath("$.evidence.rows[199].recordId").value("2"))
                .andExpect(jsonPath("$.evidence.truncatedSources[0]").value("ORDERS"))
                .andExpect(jsonPath("$.evidence.gaps", org.hamcrest.Matchers.hasItems("TRUNCATED", "NO_FINANCE", "NO_AUDIT")));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String path, long store, String charge) {
        return post(path).header("Origin", "http://localhost").session(operator()).locale(PT)
                .param("storeId", Long.toString(store)).param("provider", "EFI").param("environment", "PRODUCTION").param("charge", charge)
                .param("from", "2026-10-04").param("to", "2026-10-05");
    }

    private static MockHttpSession operator() {
        var session = new MockHttpSession();
        backofficeAdmin(session);
        return session;
    }

    static OperatorAccounts operatorAccountsFixture() {
        return testOperatorAccounts();
    }

    private FinancialEntry finance(long store, String reference, String parent, FinancialEntry.Stage stage,
                                   PaymentEnvironment environment, LocalDate date, String status) {
        return ledger.record(new FinancialEntry(null, PaymentProviderType.EFI, "default",
                environment == null ? PaymentEnvironment.PRODUCTION : environment, reference, "1",
                stage, parent, store, null, null, null, "BRL",
                stage == PAYMENT ? BigDecimal.TEN : null, null, null, stage == ADJUSTMENT ? BigDecimal.TEN.negate() : null,
                date, null, null, status, CONFIRMED, "REPORT", "secret-canary", START, null, null), "operator");
    }

    private void webhook(long store, String reference, Instant timestamp) {
        var event = new PaymentWebhookEvent();
        event.setStoreId(store);
        event.setProvider(PaymentProviderType.EFI);
        event.setProviderResourceId(reference);
        event.setEventKey(UUID.randomUUID().toString());
        event.setEventType("secret-canary");
        event.setPayloadJson("{\"private\":\"secret-canary\"}");
        webhooks.save(event);
        jdbc.update("update payment_webhook_events set received_at = ? where id = ?",
                java.sql.Timestamp.from(timestamp), event.getId());
    }

    private void audit(long store, Instant timestamp, String actor) {
        var event = new UserJourneyAudit();
        event.storeId = store;
        event.occurredAt = timestamp;
        event.actor = actor;
        event.action = "AdminController.updateField";
        event.route = "/admin/secret-canary";
        event.journeyId = UUID.randomUUID().toString();
        event.method = "POST";
        event.outcome = "COMPLETED";
        event.afterState = "secret-canary";
        audits.save(event);
    }

    public static String jsonExtract(String document, String path) throws Exception {
        var node = new ObjectMapper().readTree(document).get(path.substring(2));
        return node == null ? null : node.toString();
    }

    public static String jsonUnquote(String serializedNode) throws Exception {
        return serializedNode == null ? null : new ObjectMapper().readTree(serializedNode).asText();
    }

    public static String sha2(String value, int bits) {
        if (bits != 256) throw new IllegalArgumentException("Expected SHA-256");
        return value == null ? null : FinancialLedger.hash(value);
    }
}
