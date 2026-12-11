package br.com.nuvemcustomfields.migration;

import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.config.StorefrontCacheEntityListener;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.service.EmailDispatchGuardService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;

import java.net.URI;
import java.sql.Timestamp;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Explicit CI gate: mvn -Dskip.frontend=true -Dtest=MysqlMigrationContractIT
 * -Dncf.migration.mysql.url=jdbc:mysql://127.0.0.1:3306/ncf_migration_test_contract
 * -Dncf.migration.mysql.password=... test
 * Uses only randomly named disposable schemas on a loopback test server. Never cleans an existing schema.
 */
class MysqlMigrationContractIT {
    @Test void backfillsEmailDispatchesFromPopulatedV110AndBlocksReplay() {
        isolatedDatabase(source -> {
            var jdbc = new JdbcTemplate(source);
            assertThat(jdbc.queryForObject("SELECT @@SESSION.sql_mode", String.class))
                    .contains("STRICT_TRANS_TABLES", "NO_ZERO_DATE");
            assertThat(flyway(source, "110").migrate().targetSchemaVersion).isEqualTo("110");
            jdbc.update("INSERT INTO stores(store_id,access_token,plan) VALUES (900099,'fixture','FREE')");
            jdbc.update("""
                    INSERT INTO nc39_activation_email_outbox
                        (store_id, installed_at, step, state, next_attempt_at, template_version, created_at, sent_at)
                    VALUES
                        (900099, '2026-01-01', 'D3', 'SENT', NOW(6), 'test', '2026-01-03 12:00:00.123456', NULL),
                        (900099, '2026-01-02', 'D3', 'SENT', NOW(6), 'test', '2026-01-04 12:00:00.123456', NULL),
                        (900099, '2026-01-01', 'D7', 'PENDING', NOW(6), 'test', NOW(6), NULL),
                        (900099, '2026-01-01', 'D11', 'SENT', NOW(6), 'test', '2026-01-05', NULL),
                        (900099, '2026-01-02', 'D11', 'SENT', NOW(6), 'test', '2026-01-06', '2026-01-07 12:00:00.654321')
                    """);
            jdbc.update("INSERT INTO winback_campaigns(id,store_id,uninstalled_at) VALUES ('campaign',900099,NOW(6))");
            jdbc.update("""
                    INSERT INTO winback_emails(id,campaign_id,step,status,created_at) VALUES
                        ('email','campaign','FOLLOWUP','SENT','2026-01-08 12:00:00.123456'),
                        ('draft','campaign','FEATURE_DELIVERED','DRAFT',NOW(6))
                    """);
            jdbc.update("""
                    INSERT INTO renewal_failure_emails(store_id,provider,subscription_id,payment_id,state,created_at)
                    VALUES (900099,'EFI','sub','pay','SENT','2026-01-09 12:00:00.123456')
                    """);
            jdbc.update("""
                    INSERT INTO configuration_pause_emails(store_id,state,paused_products,created_at)
                    VALUES (900099,'SENT','[]','2026-01-10 12:00:00.123456')
                    """);
            jdbc.update("""
                    INSERT INTO store_email_history(id,store_id,category,source_key,state,attempted_at)
                    VALUES ('legacy',900099,'WINBACK_FEEDBACK','history:legacy','ACCEPTED','2026-01-11 12:00:00.123456'),
                           ('manual',900099,'MANUAL','history:manual','ACCEPTED',NOW(6)),
                           ('overlap',900099,'ACTIVATION_D3','history:overlap','ACCEPTED',NOW(6))
                    """);
            var original = snapshot(jdbc);

            var upgrade = flyway(source, "111");
            var migration = upgrade.migrate();
            assertThat(migration.targetSchemaVersion).isEqualTo("111");
            assertThat(migration.migrationsExecuted).isEqualTo(1);
            assertThat(upgrade.validateWithResult().validationSuccessful).isTrue();
            assertThat(upgrade.migrate().migrationsExecuted).isZero();
            assertThat(snapshot(jdbc)).containsAllEntriesOf(original);
            assertThat(jdbc.queryForList("SELECT email_type FROM email_dispatch_once_guard WHERE store_id=900099", String.class))
                    .containsExactlyInAnyOrder("ACTIVATION_D3", "ACTIVATION_D11", "WINBACK_FOLLOWUP",
                            "RENEWAL_FAILURE", "CONFIGURATION_PAUSE", "WINBACK_FEEDBACK");
            var dates = Map.of("ACTIVATION_D3", "2026-01-03 12:00:00.123456",
                    "ACTIVATION_D11", "2026-01-07 12:00:00.654321",
                    "WINBACK_FOLLOWUP", "2026-01-08 12:00:00.123456",
                    "RENEWAL_FAILURE", "2026-01-09 12:00:00.123456",
                    "CONFIGURATION_PAUSE", "2026-01-10 12:00:00.123456",
                    "WINBACK_FEEDBACK", "2026-01-11 12:00:00.123456");
            var guard = new EmailDispatchGuardService(jdbc, new DataSourceTransactionManager(source));
            dates.forEach((type, expected) -> {
                var saved = jdbc.queryForMap("""
                        SELECT source_key, reserved_at, dispatched_at FROM email_dispatch_once_guard
                        WHERE store_id=900099 AND email_type=?
                        """, type);
                assertThat(saved).containsEntry("reserved_at", Timestamp.valueOf(expected))
                        .containsEntry("dispatched_at", Timestamp.valueOf(expected));
                assertThatThrownBy(() -> guard.enforceAtTransport(900099, type, (String) saved.get("source_key")))
                        .isInstanceOf(EmailDispatchGuardService.DuplicateEmailDispatchException.class);
                assertThat(guard.tryReserve(900099, type, "another-source")).isFalse();
            });
            assertThat(guard.tryReserve(900099, "ACTIVATION_D7", "first-eligible")).isTrue();
            assertThat(guard.tryReserve(900100, "ACTIVATION_D3", "another-store")).isTrue();
        });
    }

    @Test void complementsMigrationPreservesExistingStoresAndErasesTheirOffers() {
        isolatedDatabase(source -> {
            var jdbc = new JdbcTemplate(source);
            flyway(source,"90").migrate();
            jdbc.update("INSERT INTO stores(store_id,access_token,plan) VALUES(900091,'test','FREE')");
            assertThat(flyway(source,"91").migrate().migrationsExecuted).isEqualTo(1);
            String offer = """
                    INSERT INTO product_complement_offers
                    (id,store_id,parent_product_id,parent_name,complement_name,label,creation_state)
                    VALUES (?,900091,10,'Agenda','Passante','Adicionar passante','PENDING')
                    """;
            jdbc.update(offer, "first");
            jdbc.update(offer, "second");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_complement_offers", Integer.class)).isEqualTo(2);
            jdbc.update("DELETE FROM stores WHERE store_id=900091");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_complement_offers", Integer.class)).isZero();
        });
    }

    @Test void financialAgendaMigratesFromV89AndPersistsAuditableIdempotentEntries() {
        isolatedDatabase(source -> {
            flyway(source,"89").migrate();
            assertThat(flyway(source,"90").migrate().migrationsExecuted).isEqualTo(1);
            var ledger=new br.com.nuvemcustomfields.finance.FinancialLedger(new JdbcTemplate(source),
                    com.fasterxml.jackson.databind.json.JsonMapper.builder().findAndAddModules().build());
            var entry=new br.com.nuvemcustomfields.finance.FinancialEntry(null,
                    br.com.nuvemcustomfields.entity.PaymentProviderType.EFI,"default",br.com.nuvemcustomfields.entity.PaymentEnvironment.PRODUCTION,
                    "charge-migration","1",br.com.nuvemcustomfields.finance.FinancialEntry.Stage.PAYMENT,null,null,null,"BR","card","BRL",
                    new java.math.BigDecimal("19.99"),null,null,null,java.time.LocalDate.of(2026,11,17),java.time.LocalDate.of(2026,11,17),null,"paid",
                    br.com.nuvemcustomfields.finance.FinancialEntry.Certainty.CONFIRMED,"API","Consulta sanitizada de teste",java.time.Instant.now(),null,null);
            var saved=ledger.record(entry,"migration-test");ledger.record(entry,"migration-test");
            assertThat(ledger.entries()).hasSize(1);assertThat(ledger.history(saved.key())).hasSize(1);
            assertThat(ledger.require(saved.key()).gross()).isEqualByComparingTo("19.99");
            assertThat(flyway(source,"90").validateWithResult().validationSuccessful).isTrue();
        });
    }

    @Test void addsDodoWinbackIntentWithoutChangingExistingEfiCoupons() {
        isolatedDatabase(source -> {
            var jdbc=new JdbcTemplate(source);flyway(source,"88").migrate();
            jdbc.update("INSERT INTO stores(store_id,access_token,plan) VALUES(900089,'test','FREE')");
            jdbc.update("INSERT INTO winback_campaigns(id,store_id,uninstalled_at) VALUES('winback-migration',900089,NOW())");
            jdbc.update("INSERT INTO winback_coupons(code,store_id,campaign_id,created_at,expires_at) VALUES('VOLTE50-LEGACY',900089,'winback-migration',NOW(),DATE_ADD(NOW(),INTERVAL 30 DAY))");
            assertThat(flyway(source,"89").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT provider FROM winback_coupons WHERE store_id=900089",String.class)).isEqualTo("EFI");
            assertThat(jdbc.queryForObject("SELECT native_sync_attempts FROM winback_coupons WHERE store_id=900089",Integer.class)).isZero();
            jdbc.update("UPDATE winback_coupons SET provider='DODO_TEST',provider_environment='SANDBOX',native_discount_id='dsc_first',native_confirmed_at=NOW(),native_sync_attempts=1 WHERE store_id=900089");
            assertThat(jdbc.queryForObject("SELECT native_discount_id FROM winback_coupons WHERE store_id=900089",String.class)).isEqualTo("dsc_first");
            assertThat(flyway(source,"89").validateWithResult().validationSuccessful).isTrue();validateHibernateAndReadField(source,null);
        });
    }

    @Test void addsDodoCouponsWithoutChangingExistingEfiDefinitions() {
        isolatedDatabase(source -> {
            var jdbc=new JdbcTemplate(source);flyway(source,"87").migrate();
            jdbc.update("INSERT INTO upgrade_coupons(code,discount_percent,environment,target_plan,enabled,max_uses_per_store,used_count,purpose,created_at,updated_at) VALUES('EFI_FIRST30',30,'SANDBOX','PREMIUM',true,1,0,'FIRST_PAYMENT',NOW(),NOW())");
            assertThat(flyway(source,"88").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT provider FROM upgrade_coupons WHERE code='EFI_FIRST30'",String.class)).isEqualTo("EFI");
            assertThat(jdbc.queryForObject("SELECT native_discount_id FROM upgrade_coupons WHERE code='EFI_FIRST30'",String.class)).isNull();
            jdbc.update("INSERT INTO upgrade_coupons(code,discount_percent,environment,target_plan,enabled,max_uses_per_store,used_count,purpose,provider,native_discount_id,created_at,updated_at) VALUES('DODO_FIRST30',30,'SANDBOX','PREMIUM',true,1,0,'FIRST_PAYMENT','DODO','dsc_first',NOW(),NOW())");
            assertThat(jdbc.queryForObject("SELECT provider FROM upgrade_coupons WHERE code='DODO_FIRST30'",String.class)).isEqualTo("DODO");
            assertThat(flyway(source,"88").validateWithResult().validationSuccessful).isTrue();
            validateHibernateAndReadField(source,null);
        });
    }

    @Test void addsFirstPaymentCouponsWithoutReclassifyingUpgradeHistory() {
        isolatedDatabase(source -> {
            var jdbc = new JdbcTemplate(source); flyway(source, "86").migrate();
            jdbc.update("INSERT INTO upgrade_coupons(code,discount_percent,environment,target_plan,enabled,max_uses_per_store,used_count,created_at,updated_at) VALUES('LEGACY30',30,'SANDBOX','PREMIUM_ULTRA',true,1,1,NOW(),NOW())");
            Long id = jdbc.queryForObject("SELECT id FROM upgrade_coupons WHERE code='LEGACY30'", Long.class);
            jdbc.update("INSERT INTO upgrade_coupon_uses(coupon_id,store_id,adjustment_id,status,created_at) VALUES(?,900087,'legacy-adjustment','USED',NOW())", id);
            assertThat(flyway(source, "87").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT purpose FROM upgrade_coupons WHERE id=?", String.class, id)).isEqualTo("UPGRADE");
            assertThat(jdbc.queryForObject("SELECT adjustment_id FROM upgrade_coupon_uses WHERE coupon_id=?", String.class, id)).isEqualTo("legacy-adjustment");
            jdbc.update("INSERT INTO upgrade_coupon_uses(coupon_id,store_id,payment_reference,coupon_code,status,regular_amount,first_amount,created_at) VALUES(?,900088,'first-checkout-reference','FIRST30','RESERVED',19.99,13.99,NOW())", id);
            assertThat(jdbc.queryForObject("SELECT first_amount FROM upgrade_coupon_uses WHERE payment_reference='first-checkout-reference'", java.math.BigDecimal.class)).isEqualByComparingTo("13.99");
            assertThat(flyway(source, "87").validateWithResult().validationSuccessful).isTrue();
            validateHibernateAndReadField(source, null);
        });
    }

    @Test void addsRateBoxFromV82AndPreservesConservativePaidDates() {
        isolatedDatabase(source->{
            var jdbc=new JdbcTemplate(source);flyway(source,"82").migrate();
            jdbc.update("INSERT INTO payment_subscriptions(store_id,provider,provider_environment,external_reference,plan,country_code,currency,amount_value,status,access_active,created_at,updated_at,current_period_start) VALUES(900083,'CREEM','PRODUCTION','rate-migration-1','PREMIUM_PLUS','BR','USD',10,'ACTIVE',true,'2026-10-01 00:00:00','2026-11-10 00:00:00','2026-11-01 00:00:00')");
            jdbc.update("INSERT INTO payment_subscriptions(store_id,provider,provider_environment,external_reference,plan,country_code,currency,amount_value,status,access_active,created_at,updated_at) VALUES(900084,'CREEM','PRODUCTION','rate-migration-2','PREMIUM_PLUS','BR','USD',10,'ACTIVE',true,'2026-10-01 00:00:00','2026-11-10 00:00:00')");
            jdbc.update("INSERT INTO plan_events(store_id,from_plan,to_plan,source,created_at) VALUES(900083,'FREE','PREMIUM_PLUS','PAYMENT_WEBHOOK','2026-10-02 00:00:00')");
            jdbc.update("INSERT INTO plan_events(store_id,from_plan,to_plan,source,created_at) VALUES(900084,'FREE','PREMIUM_PLUS','PAYMENT_WEBHOOK','2026-10-02 00:00:00')");
            assertThat(flyway(source,"83").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT paid_started_at FROM payment_subscriptions WHERE store_id=900083",java.sql.Timestamp.class).toLocalDateTime())
                .isEqualTo(java.time.LocalDateTime.of(2026,11,1,0,0));
            assertThat(jdbc.queryForObject("SELECT paid_started_at FROM payment_subscriptions WHERE store_id=900084",java.sql.Timestamp.class)).isNull();
            jdbc.update("INSERT INTO merchant_ratings(id,store_id,displayed_at,rating,comment,rated_at) VALUES('00000000-0000-0000-0000-000000090083',900083,NOW(6),4,'Melhorar opções',NOW(6))");
            assertThat(jdbc.queryForObject("SELECT rating FROM merchant_ratings WHERE store_id=900083",Integer.class)).isEqualTo(4);
            assertThatThrownBy(()->jdbc.update("INSERT INTO merchant_ratings(id,store_id,displayed_at,rating) VALUES('00000000-0000-0000-0000-000000090084',900083,NOW(6),6)")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            validateHibernateAndReadField(source,null);
            assertThat(flyway(source,null).migrate().migrationsExecuted).isZero();
        });
    }
    @Test void addsBatchOperationsAndPermanentBlocksFromV80() {
        isolatedDatabase(source -> {
            var jdbc = new JdbcTemplate(source);
            flyway(source,"80").migrate();
            assertThat(flyway(source,"82").migrate().migrationsExecuted).isEqualTo(2);
            jdbc.update("insert into store_access_blocks(store_id,blocked_at) values(900082,NOW(6))");
            assertThat(jdbc.queryForObject("select count(*) from store_access_blocks where store_id=900082",Long.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from template_batches",Long.class)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from template_product_sources",Long.class)).isZero();
            validateHibernateAndReadField(source,null);
        });
    }
    @Test void delaysPreviouslyPendingRenewalEmailsWhenWebhookBufferIsInstalled() {
        isolatedDatabase(source->{
            var jdbc=new JdbcTemplate(source);flyway(source,"79").migrate();
            jdbc.update("INSERT INTO renewal_failure_emails(store_id,provider,subscription_id,payment_id,state,created_at,next_attempt_at) VALUES(900080,'EFI','sub-80','payment-80','PENDING',NOW(6),NOW(6))");
            jdbc.update("INSERT INTO renewal_failure_emails(store_id,provider,subscription_id,payment_id,state,created_at,next_attempt_at) VALUES(900080,'EFI','sub-80','payment-81','SENT',NOW(6),NOW(6))");
            assertThat(flyway(source,"80").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT TIMESTAMPDIFF(SECOND,created_at,next_attempt_at) FROM renewal_failure_emails WHERE payment_id='payment-80'",Long.class)).isEqualTo(3600L);
            assertThat(jdbc.queryForObject("SELECT TIMESTAMPDIFF(SECOND,created_at,next_attempt_at) FROM renewal_failure_emails WHERE payment_id='payment-81'",Long.class)).isZero();
            validateHibernateAndReadField(source,null);
        });
    }
    @Test void addsSuggestionResponsesWithoutLosingExistingRequestsAndCascadesErasure() {
        isolatedDatabase(source->{
            var jdbc=new JdbcTemplate(source);flyway(source,"78").migrate();
            jdbc.update("INSERT INTO feature_requests(id,store_id,title,description,plan_at_submission,submission_token,created_at,next_notification_at) VALUES(900079,900079,'Arquivos','Quero arquivos','FREE','00000000-0000-0000-0000-000000090079',NOW(),NOW())");
            assertThat(flyway(source,"79").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT status FROM feature_requests WHERE id=900079",String.class)).isEqualTo("RECEIVED");
            assertThat(jdbc.queryForObject("SELECT revision FROM feature_requests WHERE id=900079",Long.class)).isZero();
            jdbc.update("INSERT INTO feature_request_updates(request_id,status,message,submission_token,email_state) VALUES(900079,'AVAILABLE','Já disponível','00000000-0000-0000-0000-000000090078','PENDING')");
            validateHibernateAndReadField(source,null);
            jdbc.update("DELETE FROM feature_requests WHERE id=900079");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feature_request_updates",Long.class)).isZero();
        });
    }
    @Test void upgradesPopulatedV53ThroughV54AndV55WithoutLosingExistingData() {
        isolatedDatabase(source -> {
            var jdbc = new JdbcTemplate(source);
            var baseline = flyway(source, "53");
            baseline.migrate();
            assertThat(baseline.validateWithResult().validationSuccessful).isTrue();
            jdbc.update("INSERT INTO stores (store_id, access_token, plan) VALUES (900001, 'test-only', 'PREMIUM_ULTRA')");
            jdbc.update("INSERT INTO personalization_rules (store_id, product_id, product_name) VALUES (900001, 123, 'Bolsa de teste')");
            Long rule = jdbc.queryForObject("SELECT id FROM personalization_rules WHERE store_id=900001", Long.class);
            for (String type : List.of("TEXT", "TEXTAREA", "NUMBER", "SELECT", "IMAGE_SELECT")) {
                jdbc.update("INSERT INTO personalization_fields (rule_id,label,field_type,required,max_length,sort_order,options_text,image_options_json) VALUES (?,?,?,true,100,0,?,?)",
                        rule, "Cor " + type, type, "Azul marinho\nVerde oliva",
                        type.equals("IMAGE_SELECT") ? "[{\"id\":\"00000000-0000-0000-0000-000000000001\",\"label\":\"Azul marinho\"}]" : null);
            }
            Long imageField = jdbc.queryForObject("SELECT id FROM personalization_fields WHERE field_type='IMAGE_SELECT'", Long.class);
            jdbc.update("INSERT INTO personalization_images (id,store_id,product_id,field_id,bucket,preview_key,thumbnail_key,state,created_at,updated_at,retry_at) VALUES ('00000000-0000-0000-0000-000000000001',900001,123,?,'test-only','preview.jpg','thumbnail.jpg','READY',NOW(),NOW(),NOW())", imageField);
            var original = snapshot(jdbc);

            var zoom = flyway(source, "54");
            assertThat(zoom.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(snapshot(jdbc)).isEqualTo(original);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personalization_fields WHERE show_image_zoom=true", Integer.class)).isEqualTo(5);
            jdbc.update("UPDATE personalization_fields SET show_image_zoom=false WHERE id=?", imageField);
            assertThatThrownBy(() -> validateHibernateAndReadField(source, null, false))
                    .hasRootCauseInstanceOf(org.hibernate.tool.schema.spi.SchemaManagementException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='personalization_fields' AND column_name='mobile_image_columns'", Integer.class)).isZero();

            var columns = flyway(source, "55");
            assertThat(columns.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(snapshot(jdbc)).isEqualTo(original);
            assertThat(jdbc.queryForObject("SELECT show_image_zoom FROM personalization_fields WHERE id=?", Boolean.class, imageField)).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personalization_fields WHERE mobile_image_columns IS NULL", Integer.class)).isEqualTo(5);
            // Check V55 independently; later catalog/report migrations are also expected.
            var latest = flyway(source, null);
            int pending = latest.info().pending().length;
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(pending);
            assertThat(latest.validateWithResult().validationSuccessful).isTrue();
            var upgraded = snapshot(jdbc);
            // Later migrations may add rows, tables and columns. Every original column value must survive.
            original.forEach((table, rows) -> rows.forEach(row ->
                    assertThat(upgraded.get(table)).as("Preserved V53 data in %s: %s", table, row)
                            .anySatisfy(actual -> assertThat(actual).containsAllEntriesOf(row))));
            assertThat(latest.migrate().migrationsExecuted).isZero();
            assertThat(snapshot(jdbc)).isEqualTo(upgraded);

            // Old writers omit both new columns; defaults must work in actual MySQL as well as H2.
            jdbc.update("INSERT INTO personalization_fields (rule_id,label,field_type) VALUES (?,'Campo legado','TEXT')", rule);
            assertThat(jdbc.queryForObject("SELECT show_image_zoom FROM personalization_fields WHERE label='Campo legado'", Boolean.class)).isTrue();
            assertThat(jdbc.queryForObject("SELECT mobile_image_columns FROM personalization_fields WHERE label='Campo legado'", Integer.class)).isNull();
            jdbc.update("UPDATE personalization_fields SET mobile_image_columns=3 WHERE id=?", imageField);
            validateHibernateAndReadField(source, imageField);
        });
    }

    @Test void upgradesV72ToPlanAccessWithoutChangingBuyerFilesOrSessions() {
        isolatedDatabase(source -> {
            var jdbc=new JdbcTemplate(source);
            flyway(source,"72").migrate();
            jdbc.update("INSERT INTO stores(store_id,access_token,plan) VALUES(900003,'test-only','PREMIUM_ULTRA')");
            jdbc.update("INSERT INTO buyer_upload_entitlements(store_id,offer_code,quota_bytes,enabled,created_at) VALUES(900003,'BUYER_UPLOAD_V1',25000000000,true,NOW())");
            jdbc.update("INSERT INTO buyer_uploads(id,store_id,product_id,field_id,session_hash,request_id,size_bytes,state,order_id,order_item_id,created_at,expires_at,bucket,object_key) VALUES('file-test',900003,123,456,'session-test','request-test',100,'ORDERED',789,987,NOW(),DATE_ADD(NOW(),INTERVAL 90 DAY),'private-test','test/art.png')");
            jdbc.update("INSERT INTO buyer_upload_sessions(session_hash,store_id,created_at,expires_at) VALUES('session-test',900003,NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY))");
            var files=jdbc.queryForList("SELECT * FROM buyer_uploads");
            var sessions=jdbc.queryForList("SELECT * FROM buyer_upload_sessions");
            assertThat(flyway(source,"73").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT * FROM buyer_uploads")).isEqualTo(files);
            assertThat(jdbc.queryForList("SELECT * FROM buyer_upload_sessions")).isEqualTo(sessions);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='buyer_upload_entitlements'",Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='payment_subscriptions' AND column_name='buyer_upload_offer'",Integer.class)).isZero();
        });
    }

    @Test void multipleFilesMigrationDefaultsOldFieldsToOneAndCleanupKeepsWarnings() {
        isolatedDatabase(source -> {
            var jdbc=new JdbcTemplate(source);flyway(source,"75").migrate();
            jdbc.update("INSERT INTO personalization_rules(id,store_id,product_id) VALUES(900077,900077,123)");
            jdbc.update("INSERT INTO personalization_fields(id,rule_id,label,field_type) VALUES(900077,900077,'Arte','FILE_UPLOAD')");
            jdbc.update("INSERT INTO integration_logs(store_id,level,event_type,message) VALUES(900077,'INFO','storefront.sdk.rendered','routine'),(900077,'WARN','storefront.sdk.rendered','warning'),(900077,'ERROR','other.error','error')");
            var latest=flyway(source,null);latest.migrate();
            assertThat(jdbc.queryForObject("SELECT max_files FROM personalization_fields WHERE id=900077",Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM integration_logs WHERE store_id=900077 AND level='INFO'",Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM integration_logs WHERE store_id=900077 AND level IN ('WARN','ERROR')",Integer.class)).isEqualTo(2);
            assertThat(latest.migrate().migrationsExecuted).isZero();validateHibernateAndReadField(source,null);
        });
    }

    @Test void upgradesProductionV70AndKeepsBothManualOverrideAndHistoricalUploadLocation() {
        isolatedDatabase(source -> {
            var jdbc=new JdbcTemplate(source);
            var production=flyway(source,"70");production.migrate();
            jdbc.update("INSERT INTO stores(store_id,access_token,plan,manual_plan_override) VALUES(900004,'test-only','PREMIUM_PLUS',true)");
            assertThat(flyway(source,"74").migrate().migrationsExecuted).isEqualTo(4);
            jdbc.update("INSERT INTO buyer_uploads(id,store_id,product_id,field_id,session_hash,request_id,size_bytes,state,created_at,expires_at,bucket,object_key) VALUES('legacy-aws',900004,123,456,'session','request',100,'TEMPORARY',NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),'original-bucket','original/key')");
            var latest=flyway(source,null);
            int pending=latest.info().pending().length;
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(pending);
            assertThat(latest.validateWithResult().validationSuccessful).isTrue();
            assertThat(jdbc.queryForObject("SELECT manual_plan_override FROM stores WHERE store_id=900004",Boolean.class)).isTrue();
            assertThat(jdbc.queryForObject("SELECT buyer_upload_storage_provider FROM stores WHERE store_id=900004",String.class)).isNull();
            assertThat(jdbc.queryForObject("SELECT storage_provider FROM buyer_uploads WHERE id='legacy-aws'",String.class)).isEqualTo("AWS_S3");
            assertThat(jdbc.queryForObject("SELECT bucket FROM buyer_uploads WHERE id='legacy-aws'",String.class)).isEqualTo("original-bucket");
            assertThat(jdbc.queryForObject("SELECT object_key FROM buyer_uploads WHERE id='legacy-aws'",String.class)).isEqualTo("original/key");
            assertThat(latest.migrate().migrationsExecuted).isZero();
        });
    }

    @Test void preservesHistoricalFieldNamesAndQueuesReclassificationOnMysql() {
        isolatedDatabase(source -> {
            var jdbc=new JdbcTemplate(source);
            flyway(source,"58").migrate();
            jdbc.update("INSERT INTO stores(store_id,access_token,plan) VALUES(900002,'test-only','PREMIUM')");
            jdbc.update("INSERT INTO personalization_rules(store_id,product_id,product_name) VALUES(900002,123,'Teste')");
            Long rule=jdbc.queryForObject("SELECT id FROM personalization_rules WHERE store_id=900002",Long.class);
            for (String name:List.of("Nome [gravar]","nome [gravar]"))
                jdbc.update("INSERT INTO personalization_fields(rule_id,label,field_type) VALUES(?,?,'TEXT')",rule,name);
            jdbc.update("INSERT INTO store_sales_sync(store_id,complete,personalized_value_backfilled,last_synced_at) VALUES(900002,true,true,'2026-10-01 12:00:00')");
            flyway(source,"59").migrate();
            assertThat(jdbc.queryForList("SELECT property_name FROM personalization_field_history WHERE store_id=900002",String.class))
                    .containsExactlyInAnyOrder("Nome (gravar)","nome (gravar)");
            assertThat(jdbc.queryForObject("SELECT complete FROM store_sales_sync WHERE store_id=900002",Boolean.class)).isFalse();
            assertThat(jdbc.queryForObject("SELECT last_synced_at FROM store_sales_sync WHERE store_id=900002",java.sql.Timestamp.class))
                    .isEqualTo(java.sql.Timestamp.valueOf("2026-10-01 12:00:00"));
            flyway(source,"60").migrate();
            assertThat(jdbc.queryForObject("SELECT historical_through FROM store_sales_sync WHERE store_id=900002",java.sql.Timestamp.class)).isNull();
            jdbc.update("DELETE FROM personalization_fields WHERE rule_id=?",rule);
            jdbc.update("DELETE FROM personalization_rules WHERE id=?",rule);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personalization_field_history WHERE store_id=900002",Long.class)).isEqualTo(2);
            jdbc.update("DELETE FROM stores WHERE store_id=900002");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personalization_field_history WHERE store_id=900002",Long.class)).isZero();
        });
    }

    @Test void upgradesPopulatedV104WithoutRestrictingExistingPersonalization() {
        isolatedDatabase(source -> {
            var jdbc = new JdbcTemplate(source);
            flyway(source, "104").migrate();
            jdbc.update("INSERT INTO stores(store_id,access_token,plan) VALUES(900104,'test-only','FREE')");
            jdbc.update("INSERT INTO personalization_rules(store_id,product_id) VALUES(900104,123)");
            Long rule = jdbc.queryForObject("SELECT id FROM personalization_rules WHERE store_id=900104", Long.class);
            jdbc.update("""
                    INSERT INTO personalization_fields(rule_id,label,field_type,temporal_min,temporal_days)
                    VALUES (?,'Data de entrega','DATE','2028-02-29','2')
                    """, rule);

            assertThat(flyway(source, "105").migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT variant_restricted FROM personalization_rules WHERE id=?",
                    Boolean.class, rule)).isFalse();
            assertThat(jdbc.queryForObject("SELECT personalization_variant_ids FROM personalization_rules WHERE id=?",
                    String.class, rule)).isNull();
            assertThat(jdbc.queryForMap("SELECT label,temporal_min,temporal_days FROM personalization_fields WHERE rule_id=?", rule))
                    .containsEntry("label", "Data de entrega").containsEntry("temporal_min", "2028-02-29")
                    .containsEntry("temporal_days", "2");
        });
    }

    @Test void freshInstallationMigratesAndValidatesAllEntityMappings() {
        isolatedDatabase(source -> {
            var migrations = flyway(source, null);
            assertThat(migrations.migrate().migrationsExecuted).isPositive();
            assertThat(migrations.validateWithResult().validationSuccessful).isTrue();
            validateHibernateAndReadField(source, null);
            assertThat(migrations.migrate().migrationsExecuted).isZero();
        });
    }

    private Flyway flyway(DriverManagerDataSource source, String target) {
        var config = Flyway.configure().dataSource(source).locations("classpath:db/migration").cleanDisabled(true);
        if (target != null) config.target(target);
        return config.load();
    }

    private void validateHibernateAndReadField(DriverManagerDataSource source, Long imageField) {
        validateHibernateAndReadField(source, imageField, true);
    }

    private void validateHibernateAndReadField(DriverManagerDataSource source, Long imageField, boolean migrateLatest) {
        // Preserve the intentionally incomplete schema when testing validation failures.
        if (migrateLatest) flyway(source, null).migrate();
        var context = new GenericApplicationContext();
        context.registerBean(StorefrontCacheEntityListener.class);
        context.refresh();
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPackagesToScan("br.com.nuvemcustomfields.entity");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "validate",
                "hibernate.resource.beans.container", new SpringBeanContainer(context.getBeanFactory()),
                "hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy"));
        try {
            factory.afterPropertiesSet();
            if (imageField != null) {
                try (var em = factory.getObject().createEntityManager()) {
                    var field = em.find(PersonalizationField.class, imageField);
                    var response = FieldResponse.from(field);
                    assertThat(response.showImageZoom()).isFalse();
                    assertThat(response.mobileImageColumns()).isEqualTo(3);
                    assertThat(response.options()).containsExactly("Azul marinho");
                }
            }
        } finally {
            factory.destroy();
            context.close();
        }
    }

    /** Keep column values available for subset checks after additive schema migrations. */
    private Map<String, List<Map<String, Object>>> snapshot(JdbcTemplate jdbc) {
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        for (String table : jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name<>'flyway_schema_history' ORDER BY table_name", String.class)) {
            result.put(table, jdbc.queryForList("SELECT * FROM `" + table.replace("`", "``") + "`").stream().map(row -> {
                Map<String, Object> values = new LinkedHashMap<>(row);
                if (table.equals("personalization_fields")) {
                    values.remove("show_image_zoom");
                    values.remove("mobile_image_columns");
                    values.remove("show_color_names");
                }
                return values;
            }).sorted(Comparator.comparing(Map::toString)).toList());
        }
        return result;
    }

    private void isolatedDatabase(Consumer<DriverManagerDataSource> test) {
        String url = System.getProperty("ncf.migration.mysql.url");
        assertThat(url).as("Provide the isolated MySQL URL; this gate must never silently skip").isNotBlank();
        URI address = URI.create(url.substring("jdbc:".length()));
        assertThat(address.getScheme()).isEqualTo("mysql");
        assertThat(address.getHost()).as("Only a local disposable MySQL is allowed").isEqualTo("127.0.0.1");
        assertThat(address.getPath()).isEqualTo("/ncf_migration_test_contract");
        var admin = new DriverManagerDataSource(url, "root", System.getProperty("ncf.migration.mysql.password"));
        var jdbc = new JdbcTemplate(admin);
        String schema = "ncf_migration_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            test.accept(new DriverManagerDataSource(url.replace("/ncf_migration_test_contract", "/" + schema), "root", System.getProperty("ncf.migration.mysql.password")));
        } finally {
            jdbc.execute("DROP DATABASE `" + schema + "`");
        }
    }
}
