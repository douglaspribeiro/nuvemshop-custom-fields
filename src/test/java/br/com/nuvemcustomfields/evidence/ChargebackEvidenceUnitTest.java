package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Operator;
import br.com.nuvemcustomfields.backoffice.OperatorAccounts.Role;
import br.com.nuvemcustomfields.config.BackofficeSessionInterceptor;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.finance.FinancialEntry;
import br.com.nuvemcustomfields.finance.FinancialLedger;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Filter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Gap;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.InvalidFilter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Movement;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Source;
import br.com.nuvemcustomfields.evidence.ChargebackEvidenceService.Result;
import br.com.nuvemcustomfields.i18n.Messages;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.server.ResponseStatusException;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.IExpressionContext;
import org.thymeleaf.linkbuilder.StandardLinkBuilder;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
    void scopesChargeSourcesAndParentAccountAndReportsUnscopedCommunicationsAsAGap() {
        var fixture = new ReportFixture();
        String account = FinancialLedger.hash("account");
        fixture.accounts(PaymentEnvironment.SANDBOX, account);
        var from = Timestamp.from(FROM.atStartOfDay().toInstant(ZoneOffset.UTC));
        var end = Timestamp.from(FROM.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
        String fingerprint = FinancialLedger.hash("charge-1");

        var result = fixture.find(PaymentEnvironment.SANDBOX);

        verify(fixture.entities).createQuery(contains("e.providerEnvironment = :environment"), eq(Object[].class));
        verify(fixture.webhooks).setParameter("store", 123L);
        verify(fixture.webhooks).setParameter("provider", PROVIDER);
        verify(fixture.webhooks).setParameter("environment", PaymentEnvironment.SANDBOX);
        verify(fixture.jdbc).queryForList(argThat(sql -> sql.contains("p.provider = ? and p.environment = ?")
                        && sql.contains("p.stage = 'PAYMENT'") && sql.contains("'$.storeId'")
                        && sql.contains("'$.resourceId'") && !sql.contains("entry_date")),
                eq(String.class), eq(PROVIDER.name()), eq("SANDBOX"), eq("123"), eq(fingerprint));
        verify(fixture.jdbc).query(argThat(sql -> sql.contains("e.provider = ? and e.environment = ?")
                        && sql.contains("sha2(e.account_key, 256) = ?")
                        && sql.contains("p.entry_key = json_unquote(json_extract(e.document, '$.parentKey'))")
                        && sql.contains("p.provider = e.provider and p.environment = e.environment")
                        && sql.contains("sha2(p.account_key, 256) = ?")
                        && sql.contains("json_extract(e.document, '$.storeId')")
                        && sql.contains("json_extract(p.document, '$.storeId')")
                        && sql.contains("e.observed_at >= ? and e.observed_at < ?")),
                any(RowMapper.class), eq(PROVIDER.name()), eq("SANDBOX"), eq(account), eq("123"), eq(FROM), eq(FROM),
                eq(from), eq(end), eq(fingerprint), eq(account), eq("123"), eq(fingerprint), eq(201));
        assertThat(result.rows()).isEmpty();
        assertThat(result.gaps()).contains(Gap.COMMUNICATION_ENVIRONMENT_UNKNOWN, Gap.NO_TRIAGE_MOVEMENTS);
    }

    @Test
    void ambiguousAccountOmitsChargeEvidenceButKeepsStoreActivity() {
        var fixture = new ReportFixture();
        fixture.accounts(ENVIRONMENT, FinancialLedger.hash("account"), FinancialLedger.hash("Account"));
        when(fixture.orders.getResultList()).thenReturn(Collections.singletonList(
                new Object[]{42L, Instant.parse("2026-08-01T02:00:00Z"), 1L}));

        var result = fixture.find(ENVIRONMENT);

        verify(fixture.entities, never()).createQuery(contains("from PaymentWebhookEvent"), eq(Object[].class));
        verify(fixture.jdbc).queryForList(any(String.class), eq(String.class), eq(PROVIDER.name()), eq(ENVIRONMENT.name()),
                eq("123"), eq(FinancialLedger.hash("charge-1")));
        verifyNoMoreInteractions(fixture.jdbc);
        verifyNoInteractions(fixture.ledger);
        assertThat(result.rows()).extracting(ChargebackEvidence.Row::source).containsExactly(Source.ORDERS);
        assertThat(result.gaps()).contains(Gap.AMBIGUOUS_ACCOUNT, Gap.DISPUTE_REASON_AND_DEADLINE, Gap.DISPUTE_DECISION_AND_OUTCOME)
                .doesNotContain(Gap.NO_TRIAGE_MOVEMENTS, Gap.NO_WEBHOOK, Gap.NO_FINANCE);
    }

    @Test
    void keepsDisputeAndRepeatedRefundMovementsIndividualWithoutInferringOutcome() {
        var fixture = new ReportFixture();
        fixture.accounts(ENVIRONMENT, FinancialLedger.hash("account"));
        fixture.finance(List.of(
                entry("refund-api", "refund", new BigDecimal("-10.00"), "API", "2026-08-01T01:00:00Z"),
                entry("dispute", "disputed", null, "WEBHOOK", "2026-08-01T03:00:00Z"),
                entry("refund-report", "refund", new BigDecimal("-10.00"), "REPORT", "2026-08-01T02:00:00Z"),
                entry("fee", "fee", new BigDecimal("-1.00"), "API", "2026-08-01T00:00:00Z")));

        var result = fixture.find(ENVIRONMENT);

        assertThat(result.rows()).extracting(ChargebackEvidence.Row::recordId)
                .containsExactly("dispute", "refund-report", "refund-api", "fee");
        assertThat(result.rows()).extracting(ChargebackEvidence.Row::movement)
                .containsExactly(Movement.DISPUTE, Movement.REFUND, Movement.REFUND, null);
        assertThat(result.rows().getFirst()).satisfies(row -> {
            assertThat(row.state()).isEqualTo("disputed");
            assertThat(row.amount()).isNull();
            assertThat(row.origin()).isEqualTo("WEBHOOK");
        });
        assertThat(result.rows().get(1).amount()).isEqualByComparingTo("-10.00");
        assertThat(result.gaps()).contains(Gap.DISPUTE_REASON_AND_DEADLINE, Gap.DISPUTE_DECISION_AND_OUTCOME)
                .doesNotContain(Gap.NO_TRIAGE_MOVEMENTS);
    }

    @Test
    void hiddenMovementsBeyondTheFinanceLimitDoNotAppearAsEvidence() {
        var fixture = new ReportFixture();
        fixture.accounts(ENVIRONMENT, FinancialLedger.hash("account"));
        List<FinancialEntry> entries = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            entries.add(entry("fee-" + i, "fee", null, "REPORT", "2026-08-01T01:00:00Z"));
        }
        entries.add(entry("older-refund", "refund", BigDecimal.TEN.negate(), "REPORT", "2026-08-01T00:00:00Z"));
        fixture.finance(entries);

        var result = fixture.find(ENVIRONMENT);

        assertThat(result.rows()).hasSize(200).allMatch(row -> row.movement() == null);
        assertThat(result.truncatedSources()).containsExactly(Source.FINANCE);
        assertThat(result.gaps()).contains(Gap.TRUNCATED, Gap.NO_TRIAGE_MOVEMENTS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pt-BR", "es"})
    void rendersTheSameLocalizedTriageEvidenceAndGapsInThePageAndExport(String language) {
        var fixture = new ReportFixture();
        fixture.accounts(ENVIRONMENT, FinancialLedger.hash("account"));
        fixture.finance(List.of(entry("dispute-row", "disputed", null, "REPORT", "2026-08-01T01:00:00Z"),
                entry("refund-row", "refund", BigDecimal.TEN.negate(), "API", "2026-08-01T00:00:00Z")));
        var filter = new Filter(123, PROVIDER, ENVIRONMENT, "charge-1", FROM, FROM);
        var result = fixture.find(ENVIRONMENT);
        when(service.find(filter)).thenReturn(result);

        var bundle = new ResourceBundleMessageSource();
        bundle.setBasename("messages");
        bundle.setDefaultEncoding("UTF-8");
        bundle.setFallbackToSystemLocale(false);
        var localizedController = new ChargebackEvidenceController(service, new Messages(bundle));
        var model = new ExtendedModelMap();
        var session = new MockHttpSession();
        localizedController.prepare(ADMIN, session, new MockHttpServletResponse(), model);
        Locale locale = Locale.forLanguageTag(language);
        LocaleContextHolder.setLocale(locale);
        try {
            String view = localizedController.search("123", PROVIDER.name(), ENVIRONMENT.name(), "charge-1",
                    FROM.toString(), FROM.toString(), model);
            var export = localizedController.export("123", PROVIDER.name(), ENVIRONMENT.name(), "charge-1",
                    FROM.toString(), FROM.toString()).getBody();
            var json = new ObjectMapper().findAndRegisterModules().valueToTree(export);
            String html = render(view, new Context(locale, model), bundle);
            assertThat(html).contains(export.triage().title(), export.triage().guidance(),
                    "dispute-row", "refund-row", "disputed", "2026-08-01T01:00:00Z");
            assertThat(html).contains(language.equals("es") ? "Movimiento de contracargo" : "Lançamento de contestação");
            assertThat(json.at("/evidence/rows/0/movement").asText()).isEqualTo("DISPUTE");
            assertThat(json.at("/evidence/rows/1/movement").asText()).isEqualTo("REFUND");
            assertThat(json.at("/evidence/rows/0/amount").isNull()).isTrue();
            assertThat(json.toString()).doesNotContain("charge-1", "private-evidence", "account");
            export.gaps().forEach(gap -> assertThat(html).contains(gap.description()));
            export.triage().movements().forEach(movement -> assertThat(html).contains(movement.description()));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    private static String render(String view, Context context, ResourceBundleMessageSource bundle) {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.setTemplateEngineMessageSource(bundle);
        engine.setLinkBuilder(new StandardLinkBuilder() {
            @Override
            protected String computeContextPath(IExpressionContext context, String base, Map<String, Object> parameters) {
                return "";
            }
        });
        return engine.process(view, context);
    }

    private static FinancialEntry entry(String key, String status, BigDecimal amount, String source, String observedAt) {
        return new FinancialEntry(key, PROVIDER, "account", ENVIRONMENT, "charge-1:" + key, "1",
                FinancialEntry.Stage.ADJUSTMENT, "parent", 123L, null, null, null, "BRL",
                null, null, null, amount, null, null, null, status, FinancialEntry.Certainty.PROVIDER,
                source, "private-evidence", Instant.parse(observedAt), null, null);
    }

    @SuppressWarnings("unchecked")
    private static final class ReportFixture {
        private final EntityManager entities = mock(EntityManager.class);
        private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        private final FinancialLedger ledger = mock(FinancialLedger.class);
        private final TypedQuery<Object[]> webhooks = mock(TypedQuery.class, RETURNS_SELF);
        private final TypedQuery<Object[]> audit = mock(TypedQuery.class, RETURNS_SELF);
        private final TypedQuery<Object[]> orders = mock(TypedQuery.class, RETURNS_SELF);

        private ReportFixture() {
            when(entities.createQuery(contains("from PaymentWebhookEvent"), eq(Object[].class))).thenReturn(webhooks);
            when(entities.createQuery(contains("from UserJourneyAudit"), eq(Object[].class))).thenReturn(audit);
            when(entities.createQuery(contains("from StoreOrderSales"), eq(Object[].class))).thenReturn(orders);
        }

        private void accounts(PaymentEnvironment environment, String... keys) {
            when(jdbc.queryForList(any(String.class), eq(String.class), eq(PROVIDER.name()), eq(environment.name()),
                    eq("123"), eq(FinancialLedger.hash("charge-1")))).thenReturn(List.of(keys));
        }

        private void finance(List<FinancialEntry> entries) {
            when(jdbc.query(any(String.class), any(RowMapper.class), any(Object[].class))).thenAnswer(call -> {
                RowMapper<ChargebackEvidence.Row> mapper = call.getArgument(1);
                var records = new ArrayList<ChargebackEvidence.Row>();
                var resultSet = mock(ResultSet.class);
                for (FinancialEntry entry : entries) {
                    when(resultSet.getString(1)).thenReturn(entry.key());
                    when(ledger.read(entry.key(), FinancialEntry.class)).thenReturn(entry);
                    records.add(mapper.mapRow(resultSet, records.size()));
                }
                return records;
            });
        }

        private Result find(PaymentEnvironment environment) {
            return new ChargebackEvidenceService(entities, jdbc, ledger)
                    .find(new Filter(123, PROVIDER, environment, "charge-1", FROM, FROM));
        }
    }
}
