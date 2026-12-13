package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.BuyerStorageProvider;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.PersonalizationFieldRepository;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.NEW_UPLOAD_FORMATS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BuyerUploadReleaseFlagTest {
    @Test
    void uploadApiRejectsNewSvgWhileOffAndStoresItAsAnAttachmentAfterReactivation() {
        long storeId = 12L, productId = 34L, fieldId = 56L;
        String token = "a".repeat(64);
        String id = "00000000-0000-4000-8000-000000000001";
        var fixture = new ReleaseFlagFixture();
        var db = mock(JdbcTemplate.class);
        var ledger = mock(BuyerUploadLedger.class);
        var storage = mock(BuyerFileStorage.class);
        var fields = mock(PersonalizationFieldRepository.class);
        var stores = mock(StoreRepository.class);
        var limits = mock(PlanLimitService.class);
        var transactions = mock(PlatformTransactionManager.class);
        var uploads = fixture.inject(new BuyerUploadService(db, ledger, storage, new BuyerFileValidator(),
                fields, stores, limits, transactions, new SimpleMeterRegistry()));
        ReflectionTestUtils.setField(uploads, "uploadMetrics", mock(BuyerUploadMetrics.class));

        var store = new Store();
        store.setStoreId(storeId);
        store.setPlan(PlanType.PREMIUM_PLUS);
        store.setManualPlanOverride(true);
        var rule = new PersonalizationRule();
        rule.setStoreId(storeId);
        rule.setProductId(productId);
        var field = new PersonalizationField();
        ReflectionTestUtils.setField(field, "id", fieldId);
        field.setRule(rule);
        field.setFieldType(FieldType.FILE_UPLOAD);
        field.setOptionsText("PNG\nSVG");
        rule.getFields().add(field);
        when(stores.findActiveByStoreId(storeId)).thenReturn(Optional.of(store));
        when(fields.findById(fieldId)).thenReturn(Optional.of(field));
        when(limits.storefrontFields(store, List.of(field))).thenReturn(List.of(field));
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(db.queryForObject(contains("select count(*) from buyer_upload_sessions"), eq(Long.class),
                eq(storeId), anyString(), any(Timestamp.class))).thenReturn(1L);
        when(db.queryForList(contains("select store_id from stores"), eq(storeId))).thenReturn(List.of(Map.of("store_id", storeId)));
        when(db.queryForObject(contains("select state from buyer_uploads"), eq(String.class), eq(id))).thenReturn("RESERVED");
        when(db.update(contains("set storage_provider"), any(Object[].class))).thenReturn(1);
        when(storage.forStore(storeId)).thenReturn(storage);
        when(storage.enabled()).thenReturn(true);
        when(storage.bucket()).thenReturn("private");
        when(storage.key(storeId, id)).thenReturn("upload-key");
        when(storage.provider()).thenReturn(BuyerStorageProvider.AWS_S3);

        byte[] svg = "<svg xmlns='http://www.w3.org/2000/svg'><path d='M0 0 L1 1'/></svg>".getBytes(StandardCharsets.UTF_8);
        var file = new MockMultipartFile("file", "arte.svg", "image/svg+xml", svg);
        when(ledger.reserve(eq(storeId), eq(productId), eq(fieldId), eq(token), anyString(), eq((long) svg.length)))
                .thenReturn(new BuyerUploadLedger.Entry(id, storeId, productId, fieldId, svg.length,
                        BuyerUploadLedger.State.RESERVED, null, null, Instant.now().plusSeconds(900)));

        fixture.set(NEW_UPLOAD_FORMATS, false);
        assertThatThrownBy(() -> uploads.upload(storeId, productId, fieldId, token, "off", file))
                .isInstanceOf(BuyerUploadLedger.Rejected.class);
        verify(storage, never()).put(anyString(), anyString(), any(byte[].class), anyString());

        fixture.set(NEW_UPLOAD_FORMATS, true);
        assertThat(uploads.upload(storeId, productId, fieldId, token, "on", file).id()).isEqualTo(id);
        verify(storage).put("private", "upload-key", svg, "application/octet-stream");
        verify(ledger).stored(storeId, id, token, svg.length);
    }
}
