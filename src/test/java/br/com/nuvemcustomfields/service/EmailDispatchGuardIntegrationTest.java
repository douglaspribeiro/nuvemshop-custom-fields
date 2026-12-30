package br.com.nuvemcustomfields.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.com.nuvemcustomfields.entity.ActivationEmailOutbox;
import br.com.nuvemcustomfields.entity.ConfigurationPauseEmail;
import br.com.nuvemcustomfields.entity.PaymentEnvironment;
import br.com.nuvemcustomfields.entity.PaymentProviderType;
import br.com.nuvemcustomfields.entity.PaymentSubscription;
import br.com.nuvemcustomfields.entity.PaymentSubscriptionStatus;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.ActivationEmailOutboxRepository;
import br.com.nuvemcustomfields.repository.ConfigurationPauseEmailRepository;
import br.com.nuvemcustomfields.repository.PaymentSubscriptionRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.mail.internet.MimeMessage;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {
        "nuvemshop.app-base-url=https://app.example.com",
        "notifications.ses.host=smtp.example.com",
        "notifications.ses.port=587",
        "notifications.ses.username=test-user",
        "notifications.ses.password=test-password",
        "notifications.ses.from=support@example.com"
})
class EmailDispatchGuardIntegrationTest {

    @Autowired EmailDispatchGuardService guard;
    @Autowired StoreEmailHistoryService history;
    @Autowired StoreRepository stores;
    @Autowired ActivationEmailOutboxRepository activationOutbox;
    @Autowired ConfigurationPauseEmailRepository pauseEmails;
    @Autowired PaymentSubscriptionRepository subscriptions;
    @Autowired RenewalFailureEmailService renewalFailureEmailService;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSender mailSender;

    @Test
    void classificationMatchesAllKnownAutomatedAndTransactionalTypes() {
        for (String onceType : List.of(
                "ACTIVATION_D3", "ACTIVATION_D7", "ACTIVATION_D11", "ACTIVATION_D15",
                "WINBACK_FEEDBACK", "WINBACK_FOLLOWUP", "WINBACK_FEATURE_DELIVERED",
                "CONFIGURATION_PAUSE", "RENEWAL_FAILURE", "ACTION", "FUTURE_CAMPAIGN")) {
            assertThat(EmailDispatchGuardService.isOncePerStore(onceType))
                    .as("type %s should be ONCE_PER_STORE", onceType)
                    .isTrue();
        }
        for (String perEventType : List.of("SUPPORT", "FEATURE_REQUEST", "MANUAL")) {
            assertThat(EmailDispatchGuardService.isOncePerStore(perEventType))
                    .as("type %s should be PER_EVENT", perEventType)
                    .isFalse();
        }
    }

    @Test
    void concurrentReservationAllowsExactlyOneDispatchPerStoreAndType() throws Exception {
        long storeId = 9961001L;
        int threads = 8;
        var pool = Executors.newFixedThreadPool(threads);
        var start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                String source = "activation:" + (1000 + i);
                futures.add(pool.submit(() -> {
                    start.await();
                    return guard.tryReserve(storeId, "ACTIVATION_D11", source);
                }));
            }
            start.countDown();
            long wins = 0;
            for (var future : futures) {
                if (Boolean.TRUE.equals(future.get())) {
                    wins++;
                }
            }
            assertThat(wins).isEqualTo(1L);
            assertThat(guard.alreadyDispatched(storeId, "ACTIVATION_D11")).isTrue();
            // Different type for same store is still allowed once
            assertThat(guard.tryReserve(storeId, "ACTIVATION_D7", "activation:2001")).isTrue();
            assertThat(guard.tryReserve(storeId, "ACTIVATION_D7", "activation:2002")).isFalse();
            // Same type for different store is allowed once
            assertThat(guard.tryReserve(storeId + 1, "ACTIVATION_D11", "activation:3001")).isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentReservationWithIdenticalSourceKeyAllowsExactlyOneWinner() throws Exception {
        long storeId = 9961005L;
        int threads = 8;
        String deterministicSource = "renewal:EFI:sub-det-1:pay-det-1";
        var pool = Executors.newFixedThreadPool(threads);
        var start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return guard.tryReserve(storeId, "RENEWAL_FAILURE", deterministicSource);
                }));
            }
            start.countDown();
            long wins = 0;
            for (var future : futures) {
                if (Boolean.TRUE.equals(future.get())) {
                    wins++;
                }
            }
            assertThat(wins).isEqualTo(1L);
            // Subsequent tryReserve with the exact same sourceKey also returns false
            assertThat(guard.tryReserve(storeId, "RENEWAL_FAILURE", deterministicSource)).isFalse();
            // Exactly one transport handoff succeeds for the RESERVED row, and any replay with the SAME sourceKey is blocked
            guard.enforceAtTransport(storeId, "RENEWAL_FAILURE", deterministicSource);
            assertThatThrownBy(() -> guard.enforceAtTransport(storeId, "RENEWAL_FAILURE", deterministicSource))
                    .isInstanceOf(EmailDispatchGuardService.DuplicateEmailDispatchException.class);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void transportLayerBlocksSecondAutomatedSendAndAllowsExplicitPerEventTypes() throws Exception {
        long storeId = 9961010L;
        var deliveries = new AtomicInteger();
        var sender = new TrackedMailSender(history) {
            @Override
            protected void deliver(MimeMessage message) {
                deliveries.incrementAndGet();
            }
        };

        // 1st send of ACTIVATION_D11 succeeds
        sender.send(mimeFor(storeId, "ACTIVATION_D11", "activation:501"));
        assertThat(deliveries.get()).isEqualTo(1);

        // Replay with the EXACT SAME sourceKey is blocked BEFORE SMTP
        assertThatThrownBy(() -> sender.send(mimeFor(storeId, "ACTIVATION_D11", "activation:501")))
                .isInstanceOf(MailPreparationException.class)
                .hasCauseInstanceOf(EmailDispatchGuardService.DuplicateEmailDispatchException.class);
        assertThat(deliveries.get()).isEqualTo(1);

        // 2nd send of ACTIVATION_D11 with a different source (e.g. reinstall) is blocked BEFORE SMTP
        assertThatThrownBy(() -> sender.send(mimeFor(storeId, "ACTIVATION_D11", "activation:502")))
                .isInstanceOf(MailPreparationException.class);
        assertThat(deliveries.get()).isEqualTo(1);

        // Backfilled row (dispatched_at NOT NULL) blocks replay even with identical sourceKey
        Instant historical = Instant.parse("2026-10-01T12:00:00Z");
        jdbc.update("insert into email_dispatch_once_guard(store_id, email_type, source_key, reserved_at, dispatched_at) values (?,?,?,?,?)",
                storeId, "ACTIVATION_D15", "activation:999", Timestamp.from(historical), Timestamp.from(historical));
        assertThatThrownBy(() -> sender.send(mimeFor(storeId, "ACTIVATION_D15", "activation:999")))
                .isInstanceOf(MailPreparationException.class)
                .hasCauseInstanceOf(EmailDispatchGuardService.DuplicateEmailDispatchException.class);
        assertThat(deliveries.get()).isEqualTo(1);

        // 1st send of CONFIGURATION_PAUSE succeeds; 2nd is blocked
        sender.send(mimeFor(storeId, "CONFIGURATION_PAUSE", "pause:11"));
        assertThat(deliveries.get()).isEqualTo(2);
        assertThatThrownBy(() -> sender.send(mimeFor(storeId, "CONFIGURATION_PAUSE", "pause:12")))
                .isInstanceOf(MailPreparationException.class);
        assertThat(deliveries.get()).isEqualTo(2);

        // 1st send of WINBACK_FEEDBACK succeeds; 2nd (e.g. second uninstall campaign) is blocked
        sender.send(mimeFor(storeId, "WINBACK_FEEDBACK", "winback:aaa"));
        assertThat(deliveries.get()).isEqualTo(3);
        assertThatThrownBy(() -> sender.send(mimeFor(storeId, "WINBACK_FEEDBACK", "winback:bbb")))
                .isInstanceOf(MailPreparationException.class);
        assertThat(deliveries.get()).isEqualTo(3);

        // Transactional / human types (SUPPORT, FEATURE_REQUEST, MANUAL) remain allowed per event
        sender.send(mimeFor(storeId, "SUPPORT", null));
        sender.send(mimeFor(storeId, "SUPPORT", null));
        sender.send(mimeFor(storeId, "FEATURE_REQUEST", "feature-request-update:1"));
        sender.send(mimeFor(storeId, "FEATURE_REQUEST", "feature-request-update:2"));
        sender.send(mimeFor(storeId, "MANUAL", null));
        sender.send(mimeFor(storeId, "MANUAL", null));
        assertThat(deliveries.get()).isEqualTo(9);
    }

    @Test
    void renewalFailureReservationBlocksAutomaticSendingAndKeepsManualPreviewAvailable() {
        long storeId = 9961020L;
        var store = new Store();
        store.setStoreId(storeId);
        store.setStoreName("Loja Renovação");
        store.setStoreEmail("loja@example.com");
        store.setStoreCountryCode("BR");
        store.setPlan(PlanType.FREE);
        stores.saveAndFlush(store);

        var sub = new PaymentSubscription();
        sub.setStoreId(storeId);
        sub.setProvider(PaymentProviderType.EFI);
        sub.setPlan(PlanType.PREMIUM_ULTRA);
        sub.setExternalReference("ext-" + storeId);
        sub.setCountryCode("BR");
        sub.setAmountValue(new java.math.BigDecimal("59.90"));
        sub.setCurrency("BRL");
        sub.setProviderEnvironment(PaymentEnvironment.PRODUCTION);
        sub.setProviderSubscriptionId("sub-9961020");
        sub.setLastPaymentId("pay-1");
        sub.setLastPaymentStatus("unpaid");
        sub.setStatus(PaymentSubscriptionStatus.ERROR);
        sub.setAccessActive(false);
        sub.startRenewalFailure(Instant.now().minusSeconds(100_000), "pay-1");
        subscriptions.saveAndFlush(sub);

        assertThat(guard.tryReserve(storeId, "RENEWAL_FAILURE", "renewal:EFI:sub-9961020:pay-1")).isTrue();
        var notice = renewalFailureEmailService.preview(storeId);
        assertThat(notice.eligible()).isTrue();
        var message = MailTestSupport.message();
        when(mailSender.createMimeMessage()).thenReturn(message);
        assertThatThrownBy(() -> renewalFailureEmailService.sendAutomatic(storeId, notice.fingerprint()))
                .isInstanceOf(EmailDispatchGuardService.DuplicateEmailDispatchException.class);
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void guardMigrationBackfillsHistoricalSendsWithoutDuplicates() {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:nc61_v99_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V1__create_stores.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V2__create_personalization_tables.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V17__create_multi_gateway_payments.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V33__winback_queue_outbox.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V34__winback_campaign_tracking.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V65__renewal_failure_grace_and_email.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V66__configuration_plan_pause.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V67__nc39_activation_email_outbox.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V68__nc39_email_protections.sql"),
                new org.springframework.core.io.ClassPathResource("db/migration/V69__store_email_history.sql")
        ).execute(ds);
        var db = new JdbcTemplate(ds);
        Instant past = Instant.parse("2026-10-01T12:00:00Z");

        // Seed historical sends across tables before the guard migration runs
        db.update("insert into nc39_activation_email_outbox(store_id,installed_at,step,state,attempts,next_attempt_at,sent_at,template_version) values (1001,?,'D11','SENT',1,?,?,'v1')",
                Timestamp.from(past), Timestamp.from(past), Timestamp.from(past));
        db.update("insert into nc39_activation_email_outbox(store_id,installed_at,step,state,attempts,next_attempt_at,sent_at,template_version) values (1001,?,'D11','SENT',1,?,?,'v1')",
                Timestamp.from(past.plusSeconds(86400)), Timestamp.from(past), Timestamp.from(past));
        db.update("insert into stores(store_id,access_token,scope,installed_at) values (1001,'tok','read_products',?)",
                Timestamp.from(past));
        db.update("insert into winback_campaigns(id,store_id,uninstalled_at) values ('c1',1001,?)",
                Timestamp.from(past));
        db.update("insert into winback_emails(id,campaign_id,step,status,sent_at,created_at) values ('e1','c1','FEEDBACK','SENT',?,?)",
                Timestamp.from(past), Timestamp.from(past));
        db.update("insert into renewal_failure_emails(store_id,provider,subscription_id,payment_id,state,attempts,next_attempt_at,created_at,completed_at) values (1001,'EFI','s1','p1','SENT',1,?,?,?)",
                Timestamp.from(past), Timestamp.from(past), Timestamp.from(past));
        db.update("insert into configuration_pause_emails(store_id,paused_products,state,created_at,completed_at) values (1001,'10','SENT',?,?)",
                Timestamp.from(past), Timestamp.from(past));

        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V119__email_dispatch_once_guard.sql")
        ).execute(ds);

        var backfilled = db.queryForList("select email_type from email_dispatch_once_guard where store_id=1001 order by email_type", String.class);
        assertThat(backfilled).containsExactly("ACTIVATION_D11", "CONFIGURATION_PAUSE", "RENEWAL_FAILURE", "WINBACK_FEEDBACK");
        Integer missingDispatchedAt = db.queryForObject(
                "select count(*) from email_dispatch_once_guard where store_id=1001 and dispatched_at is null",
                Integer.class);
        assertThat(missingDispatchedAt).isZero();
    }

    @Test
    void renewalFailureDispatcherMarksSkippedOnDuplicateGuardRaceInsteadOfRetrying() {
        var queue = org.mockito.Mockito.mock(br.com.nuvemcustomfields.repository.RenewalFailureEmailRepository.class);
        var subs = org.mockito.Mockito.mock(PaymentSubscriptionRepository.class);
        var renewalSvc = org.mockito.Mockito.mock(RenewalFailureEmailService.class);
        var txManager = new org.springframework.transaction.PlatformTransactionManager() {
            @Override public org.springframework.transaction.TransactionStatus getTransaction(org.springframework.transaction.TransactionDefinition def) {
                return new org.springframework.transaction.support.SimpleTransactionStatus();
            }
            @Override public void commit(org.springframework.transaction.TransactionStatus status) {}
            @Override public void rollback(org.springframework.transaction.TransactionStatus status) {}
        };
        long storeId = 9961099L;
        var row = new br.com.nuvemcustomfields.entity.RenewalFailureEmail();
        row.setStoreId(storeId);
        row.setProvider(PaymentProviderType.EFI);
        row.setSubscriptionId("sub-race");
        row.setPaymentId("pay-race");
        row.setState(br.com.nuvemcustomfields.entity.RenewalFailureEmail.State.PENDING);
        var sub = new PaymentSubscription();
        sub.setStoreId(storeId);
        sub.setProvider(PaymentProviderType.EFI);
        sub.setProviderSubscriptionId("sub-race");
        sub.startRenewalFailure(Instant.now(), "pay-race");

        org.mockito.Mockito.when(queue.findDue(org.mockito.ArgumentMatchers.eq(br.com.nuvemcustomfields.entity.RenewalFailureEmail.State.PENDING),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(row))
                .thenReturn(List.of());
        org.mockito.Mockito.when(queue.saveAndFlush(row)).thenReturn(row);
        org.mockito.Mockito.when(queue.findById(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.Optional.of(row));
        org.mockito.Mockito.when(subs.findByStoreId(storeId)).thenReturn(java.util.Optional.of(sub));
        org.mockito.Mockito.when(renewalSvc.preview(storeId)).thenReturn(
                new RenewalFailureEmailService.Notice(true, null, "m@e.com", "sub", "body", "fp-1", "Act", "https://example.com"));
        org.mockito.Mockito.doThrow(new EmailDispatchGuardService.DuplicateEmailDispatchException(storeId, "RENEWAL_FAILURE"))
                .when(renewalSvc).sendAutomatic(storeId, "fp-1");

        var dispatcher = new RenewalFailureEmailDispatcher(queue, subs, renewalSvc, txManager);
        dispatcher.dispatch();

        assertThat(row.getState()).isEqualTo(br.com.nuvemcustomfields.entity.RenewalFailureEmail.State.SKIPPED);
    }

    private static MimeMessage mimeFor(long storeId, String category, String sourceKey) throws Exception {
        var mail = MailTestSupport.message();
        var helper = new MimeMessageHelper(mail, true, "UTF-8");
        helper.setFrom("support@example.com");
        helper.setTo("merchant@example.com");
        helper.setSubject("Assunto " + category);
        helper.setText("Corpo de teste", "<p>Corpo de teste</p>");
        StoreEmailHistoryService.identify(mail, storeId, category, sourceKey);
        return mail;
    }
}
