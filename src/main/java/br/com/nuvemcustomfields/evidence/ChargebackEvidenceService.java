package br.com.nuvemcustomfields.evidence;

import br.com.nuvemcustomfields.evidence.ChargebackEvidence.DateBasis;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Filter;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Gap;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Row;
import br.com.nuvemcustomfields.evidence.ChargebackEvidence.Source;
import br.com.nuvemcustomfields.finance.FinancialEntry;
import br.com.nuvemcustomfields.finance.FinancialLedger;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static br.com.nuvemcustomfields.evidence.ChargebackEvidence.ROWS_PER_SOURCE;

@Service
public class ChargebackEvidenceService {
    private final EntityManager entities;
    private final JdbcTemplate jdbc;
    private final FinancialLedger ledger;

    public ChargebackEvidenceService(EntityManager entities, JdbcTemplate jdbc, FinancialLedger ledger) {
        this.entities = entities;
        this.jdbc = jdbc;
        this.ledger = ledger;
    }

    @Transactional(readOnly = true)
    public Result find(Filter filter) {
        Instant start = filter.from().atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant end = filter.to().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        var sources = new EnumMap<Source, List<Row>>(Source.class);
        sources.put(Source.FINANCE, finance(filter, start, end));
        sources.put(Source.WEBHOOK, events("""
                select e.id, e.receivedAt, e.status, e.providerEnvironment
                from PaymentWebhookEvent e
                where e.storeId = :store and e.provider = :provider
                  and e.providerResourceId = :charge and function('SHA2', e.providerResourceId, 256) = :digest
                  and e.receivedAt >= :start and e.receivedAt < :end
                order by e.receivedAt desc, e.id desc
                """, filter, start, end).stream().map(e -> new Row(Source.WEBHOOK, DateBasis.WEBHOOK_RECEIVED,
                text(e[1]), text(e[0]), null, text(e[2]), null, text(e[3]), null, null, null)).toList());
        sources.put(Source.INTERNAL_NOTIFICATION, events("""
                select e.id, e.createdAt, e.eventType, e.deliveredAt, e.amountValue, e.currency
                from PaymentNotificationOutbox e
                where e.storeId = :store and e.provider = :provider
                  and ((e.paymentId = :charge and function('SHA2', e.paymentId, 256) = :digest)
                    or (e.chargeId = :charge and function('SHA2', e.chargeId, 256) = :digest))
                  and e.createdAt >= :start and e.createdAt < :end
                order by e.createdAt desc, e.id desc
                """, filter, start, end).stream().map(e -> new Row(Source.INTERNAL_NOTIFICATION, DateBasis.QUEUE_CREATED,
                text(e[1]), text(e[0]), text(e[2]), e[3] != null && ((Instant) e[3]).isBefore(end) ? "DISPATCH_RECORDED" : null,
                null, null, (BigDecimal) e[4], currency(text(e[5])), null)).toList());
        sources.put(Source.RENEWAL_FAILURE_EMAIL, events("""
                select e.id, e.completedAt, e.state from RenewalFailureEmail e
                where e.storeId = :store and e.provider = :provider
                  and e.paymentId = :charge and function('SHA2', e.paymentId, 256) = :digest
                  and e.completedAt >= :start and e.completedAt < :end
                order by e.completedAt desc, e.id desc
                """, filter, start, end).stream().map(e -> new Row(Source.RENEWAL_FAILURE_EMAIL, DateBasis.EMAIL_COMPLETED,
                text(e[1]), text(e[0]), null, text(e[2]), null, null, null, null, null)).toList());
        sources.put(Source.AUDIT, activity("""
                select e.id, e.occurredAt, e.action, e.actor from UserJourneyAudit e
                where e.storeId = :store and e.occurredAt >= :start and e.occurredAt < :end
                  and e.outcome = 'COMPLETED'
                order by e.occurredAt desc, e.id desc
                """, filter, start, end).stream().map(e -> new Row(Source.AUDIT, DateBasis.ACTIVITY,
                text(e[1]), text(e[0]), action(text(e[2])), null,
                oneOf(text(e[3]), Set.of("MERCHANT", "OPERATOR", "AUTOMATION")), null, null, null, null)).toList());
        sources.put(Source.ORDERS, activity("""
                select e.id.orderId, e.createdAt, e.personalizedItems from StoreOrderSales e
                where e.id.storeId = :store and e.createdAt >= :start and e.createdAt < :end and e.personalizedItems > 0
                order by e.createdAt desc, e.id.orderId desc
                """, filter, start, end).stream().map(e -> new Row(Source.ORDERS, DateBasis.ORDER_CREATED,
                text(e[1]), text(e[0]), null, null, null, null, null, null, (Long) e[2])).toList());

        var gaps = EnumSet.of(Gap.ACCEPTANCE, Gap.PAYER, Gap.DOCUMENTS, Gap.MERCHANT_COMMUNICATION, Gap.COVERAGE);
        var truncated = new ArrayList<Source>();
        var rows = new ArrayList<Row>();
        sources.forEach((source, records) -> {
            if (records.isEmpty()) gaps.add(Gap.valueOf("NO_" + source.name()));
            if (records.size() > ROWS_PER_SOURCE) truncated.add(source);
            rows.addAll(records.subList(0, Math.min(records.size(), ROWS_PER_SOURCE)));
        });
        if (!truncated.isEmpty()) gaps.add(Gap.TRUNCATED);
        rows.sort(Comparator.comparing(ChargebackEvidenceService::sortTime).reversed().thenComparing(Row::source));
        return new Result(rows, List.copyOf(gaps), truncated);
    }

    private List<Row> finance(Filter filter, Instant start, Instant end) {
        return jdbc.query("""
                select e.document from financial_entries e
                where e.provider = ? and e.source_kind <> 'CALCULATION'
                  and json_unquote(json_extract(e.document, '$.storeId')) = ?
                  and ((e.entry_date >= ? and e.entry_date <= ?)
                    or (e.entry_date is null and e.observed_at >= ? and e.observed_at < ?))
                  and (
                    (e.stage = 'PAYMENT' and sha2(json_unquote(json_extract(e.document, '$.resourceId')), 256) = ?)
                    or (e.stage in ('RELEASE', 'ADJUSTMENT') and exists (
                      select 1 from financial_entries p
                      where p.entry_key = json_unquote(json_extract(e.document, '$.parentKey'))
                        and p.stage = 'PAYMENT' and p.provider = e.provider and p.environment = e.environment
                        and p.account_key = e.account_key
                        and json_unquote(json_extract(p.document, '$.storeId')) = ?
                        and sha2(json_unquote(json_extract(p.document, '$.resourceId')), 256) = ?
                    ))
                  )
                order by coalesce(e.entry_date, date(e.observed_at)) desc, e.observed_at desc, e.entry_key
                limit ?
                """, (rs, index) -> financialRow(ledger.read(rs.getString(1), FinancialEntry.class)),
                filter.provider().name(), Long.toString(filter.storeId()), filter.from(), filter.to(),
                Timestamp.from(start), Timestamp.from(end), FinancialLedger.hash(filter.charge()),
                Long.toString(filter.storeId()), FinancialLedger.hash(filter.charge()), ROWS_PER_SOURCE + 1);
    }

    private static Row financialRow(FinancialEntry entry) {
        return new Row(Source.FINANCE, entry.date() == null ? DateBasis.LEDGER_OBSERVED : DateBasis.LEDGER_DATE,
                entry.date() == null ? text(entry.observedAt()) : text(entry.date()), entry.key(), text(entry.stage()),
                oneOf(entry.status(), Set.of("paid", "approved", "succeeded", "pending", "failed", "cancelled",
                        "refunded", "refund", "dispute", "chargeback", "available", "ledger_posted", "unreported",
                        "date_override", "correction", "fee", "reserve_hold", "reserve_release", "anticipation", "fx")),
                oneOf(entry.source(), Set.of("API", "WEBHOOK", "REPORT", "MANUAL")), text(entry.environment()),
                documentedAmount(entry), currency(entry.currency()), null);
    }

    private static Instant sortTime(Row row) {
        return row.dateBasis() == DateBasis.LEDGER_DATE
                ? LocalDate.parse(row.date()).atStartOfDay().toInstant(ZoneOffset.UTC)
                : Instant.parse(row.date());
    }

    private static BigDecimal documentedAmount(FinancialEntry entry) {
        return entry.amountCertainty() == FinancialEntry.Certainty.CONFIRMED
                || entry.amountCertainty() == FinancialEntry.Certainty.PROVIDER ? entry.amount() : null;
    }

    private List<Object[]> events(String jpql, Filter filter, Instant start, Instant end) {
        return entities.createQuery(jpql, Object[].class)
                .setParameter("store", filter.storeId()).setParameter("provider", filter.provider())
                .setParameter("charge", filter.charge()).setParameter("digest", FinancialLedger.hash(filter.charge()))
                .setParameter("start", start).setParameter("end", end)
                .setMaxResults(ROWS_PER_SOURCE + 1).getResultList();
    }

    private List<Object[]> activity(String jpql, Filter filter, Instant start, Instant end) {
        return entities.createQuery(jpql, Object[].class)
                .setParameter("store", filter.storeId()).setParameter("start", start).setParameter("end", end)
                .setMaxResults(ROWS_PER_SOURCE + 1).getResultList();
    }

    private static String currency(String value) {
        return value != null && value.matches("[A-Z]{3}") ? value : null;
    }

    private static String action(String value) {
        return value != null && value.matches("[A-Za-z][A-Za-z0-9]{0,90}Controller\\.[A-Za-z][A-Za-z0-9_]{0,60}") ? value : null;
    }

    private static String oneOf(String value, Set<String> allowed) {
        return value != null && allowed.contains(value) ? value : null;
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    public record Result(List<Row> rows, List<Gap> gaps, List<Source> truncatedSources) {}
}
