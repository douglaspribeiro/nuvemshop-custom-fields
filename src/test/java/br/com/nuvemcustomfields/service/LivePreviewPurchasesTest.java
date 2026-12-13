package br.com.nuvemcustomfields.service;
import br.com.nuvemcustomfields.testsupport.ReleaseFlagFixture;
import static br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag.*;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class LivePreviewPurchasesTest {
    private static final long STORE = 10, PRODUCT = 20, VARIANT = 30, ORDER = 40;
    private static final long FIRST = 4_000_000_001L, SECOND = 4_000_000_002L;
    private static final String ORIGINAL = "12345678-1234-1234-1234-123456789abc";
    private static final String TOKEN = "a".repeat(64);

    private final ObjectMapper json = new ObjectMapper();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final LivePreviewService previews = mock(LivePreviewService.class);
    private final PlanLimitService limits = mock(PlanLimitService.class);
    private final OptionImageStorage optionStorage = mock(OptionImageStorage.class);
    private final NuvemshopProperties properties = mock(NuvemshopProperties.class);
    private final ProductionMediaService media = new ProductionMediaService(jdbc, optionStorage, properties);
    private final ReleaseFlagFixture release = new ReleaseFlagFixture(LIVE_PREVIEW, ULTRA_PRODUCTION, NEW_UPLOAD_FORMATS);
    private final LivePreviewPurchases purchases = release.inject(new LivePreviewPurchases(jdbc, json, stores, previews, limits, media));
    private final Store store = mock(Store.class);
    private final PersonalizationRule rule = mock(PersonalizationRule.class);
    private final LivePreview preview = new LivePreview(7L, "https://cdn.example.test/front.jpg", 8L, 10, 20, 40, 30);
    private final Map<String, String> snapshots = new HashMap<>();
    private final Map<String, Long> boundItems = new HashMap<>();

    @BeforeEach
    void setup() {
        when(stores.findActiveByStoreIdForUpdate(STORE)).thenReturn(Optional.of(store));
        when(store.getEffectivePlan()).thenReturn(PlanType.PREMIUM_ULTRA);
        when(previews.requireRule(store, PRODUCT)).thenReturn(rule);
        when(rule.isEnabled()).thenReturn(true);
        when(rule.isVariantRestricted()).thenReturn(true);
        when(rule.getVariantIds()).thenReturn(List.of(VARIANT));
        when(rule.getLivePreview()).thenReturn(preview);
        var fields = List.of(field(8L, "Nome", FieldType.TEXT), field(9L, "Arquivo", FieldType.FILE_UPLOAD));
        when(rule.getFields()).thenReturn(fields);
        when(limits.storefrontFields(store, fields)).thenReturn(fields);
        when(jdbc.update(contains("insert into live_preview_purchases"), anyString(), eq(STORE), eq(PRODUCT),
                eq(VARIANT), anyString(), any(Timestamp.class), any(Timestamp.class))).thenAnswer(call -> {
                    snapshots.put(call.getArgument(1), call.getArgument(5));
                    return 1;
                });
        when(jdbc.queryForList(contains("and created_at<=?"), eq(String.class), eq(STORE), anyString(),
                eq(PRODUCT), eq(VARIANT), any(Timestamp.class), any(Timestamp.class))).thenAnswer(call -> {
                    String id = call.getArgument(3);
                    return snapshots.containsKey(id) && !boundItems.containsKey(id)
                            ? List.of(snapshots.get(id)) : List.of();
                });
        when(jdbc.update(contains("update live_preview_purchases set order_id="), eq(ORDER), anyLong(),
                any(Timestamp.class), eq(STORE), anyString())).thenAnswer(call -> {
                    boundItems.put(call.getArgument(5), call.getArgument(2));
                    return 1;
                });
        when(jdbc.queryForList(contains("select id from live_preview_purchases where"), eq(String.class),
                eq(STORE), eq(ORDER), anyLong(), anyString())).thenAnswer(call -> {
                    String id = call.getArgument(5);
                    return call.getArgument(4).equals(boundItems.get(id)) ? List.of(id) : List.of();
                });
    }

    @Test
    void snapshotsTheSelectedVariantImageWithoutCarryingOtherVariantsIntoProduction() throws Exception {
        var front = LivePreviewComposition.ofLegacy(preview, "Frente").faces().getFirst();
        var composition = new LivePreviewComposition(List.of(new LivePreviewComposition.Face(
                front.name(), front.imageId(), front.imageUrl(), front.areas(), List.of(
                new LivePreviewComposition.VariantImage(VARIANT, 22L, "https://cdn.example.test/blue.jpg")))));
        when(rule.getLivePreviewFacesJson()).thenReturn(composition.toJson());
        String selected = LivePreviewPurchases.artifact(confirm("Ana", null));
        assertThat(json.readTree(snapshots.get(selected)).at("/faces/0/imageUrl").asText())
                .isEqualTo("https://cdn.example.test/blue.jpg");
        assertThat(json.readTree(snapshots.get(selected)).at("/faces/0/variantImages").isMissingNode()).isTrue();

        when(rule.getLivePreviewFacesJson()).thenReturn(new LivePreviewComposition(List.of(front)).toJson());
        String fallback = LivePreviewPurchases.artifact(confirm("Bia", null));
        assertThat(json.readTree(snapshots.get(fallback)).at("/faces/0/imageUrl").asText()).isEqualTo(preview.imageUrl());
        assertThat(json.readTree(snapshots.get(selected)).at("/faces/0/imageUrl").asText())
                .isEqualTo("https://cdn.example.test/blue.jpg");
    }

    @Test
    void bindsConfiguredOptionAndPermissionsToTheOrderEvenAfterTheOptionChanges() throws Exception {
        var field = field(19L, "Capa", FieldType.IMAGE_SELECT);
        field.setRule(rule);
        var original = new br.com.nuvemcustomfields.dto.ImageOption(ORIGINAL, "Floral");
        var replacement = new br.com.nuvemcustomfields.dto.ImageOption("12345678-1234-1234-1234-123456789abd", "Floral");
        field.setImageOptionsJson(ImageOptions.serialize(List.of(original)));
        var fields = List.of(field);
        when(rule.getFields()).thenReturn(fields);
        when(limits.storefrontFields(store, fields)).thenReturn(fields);
        when(limits.imageOptionLimit(PlanType.PREMIUM_ULTRA)).thenReturn(25);
        when(rule.getStoreId()).thenReturn(STORE);
        when(rule.getProductId()).thenReturn(PRODUCT);
        when(optionStorage.enabled()).thenReturn(true);
        when(properties.clientSecret()).thenReturn("synthetic-option-test-secret");
        when(jdbc.queryForList(contains("join personalization_image_references"), eq(String.class), eq(STORE),
                eq(ORIGINAL), eq(19L), eq(PRODUCT))).thenReturn(List.of(ORIGINAL));
        var area = new LivePreviewComposition.Area(19L, 10, 20, 70, 40, null, null, null, null, null, null,
                new LivePreviewComposition.PhotoPermissions(false, true, false, false, true));
        var face = new LivePreviewComposition.Face("Options", preview.imageId(), preview.imageUrl(), List.of(area));
        when(rule.getLivePreviewFacesJson()).thenReturn(new LivePreviewComposition(List.of(face)).toJson());
        var contract = FieldResponse.from(field, 25, PlanType.PREMIUM_ULTRA,
                (option, response) -> media.describe(field, option, response));
        String optionToken = contract.imageOptions().getFirst().productionVariantRefs().get(VARIANT);
        String revision = LivePreviewPurchases.revision(List.of(face), List.of(contract));
        var pose = new LivePreviewComposition.PhotoPose(0, 0, 140, false, 0);
        var adjustments = List.of(new LivePreviewPurchases.Adjustment(0, 0, pose));

        var tampered = new LivePreviewPurchases.Confirmation(PRODUCT, VARIANT, revision,
                Map.of("Capa", "Floral", "_ncf_image_19", optionToken + "x"), adjustments);
        assertThatThrownBy(() -> purchases.confirm(STORE, tampered, null)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        assertThat(media.retainPreviewOption(STORE + 1, PRODUCT, VARIANT, 19L, "Floral", "Capa", ORIGINAL, optionToken)).isFalse();
        var unapproved = new LivePreviewPurchases.Confirmation(PRODUCT, VARIANT, revision,
                Map.of("Capa", "Floral", "_ncf_image_19", optionToken),
                List.of(new LivePreviewPurchases.Adjustment(0, 0, new LivePreviewComposition.PhotoPose(10, 0, 100, false, 0))));
        assertThatThrownBy(() -> purchases.confirm(STORE, unapproved, null)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        var valid = new LivePreviewPurchases.Confirmation(PRODUCT, VARIANT, revision,
                Map.of("Capa", "Floral", "_ncf_image_19", optionToken), adjustments);
        String reference = purchases.confirm(STORE, valid, null);
        String id = LivePreviewPurchases.artifact(reference);

        field.setImageOptionsJson(ImageOptions.serialize(List.of(replacement)));
        assertThat(LivePreviewPurchases.revision(List.of(face), List.of(FieldResponse.from(field)))).isNotEqualTo(revision);
        assertThatThrownBy(() -> purchases.confirm(STORE, valid, null)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        var mismatched = line(FIRST, "", reference, null);
        mismatched.withArray("properties").addObject().put("name", "Capa").put("value", "Floral");
        mismatched.withArray("properties").addObject().put("name", "_ncf_image_19").put("value", "wrong");
        purchases.reconcile(STORE, ORDER, order(mismatched), Instant.now());
        assertThat(boundItems).isEmpty();
        var matched = line(FIRST, "", reference, null);
        matched.withArray("properties").addObject().put("name", "Capa").put("value", "Floral");
        matched.withArray("properties").addObject().put("name", "_ncf_image_19").put("value", optionToken);
        purchases.reconcile(STORE, ORDER, order(matched), Instant.now());
        assertThat(boundItems).containsEntry(id, FIRST);
        var snapshot = json.readTree(snapshots.get(id));
        assertThat(snapshot.at("/photos/0/id").asText()).isEqualTo(ORIGINAL);
        assertThat(snapshot.at("/photos/0/optionImage").asBoolean()).isTrue();
        assertThat(snapshot.at("/photos/0/pose")).isEqualTo(json.valueToTree(pose));
        assertThat(snapshot.at("/options/0/label").asText()).isEqualTo("Floral");
    }

    @Test
    void bindsThePhotoAndItsApprovedPoseToTheOriginalAfterTheModelChanges() throws Exception {
        var area = photoArea(new LivePreviewComposition.PhotoPermissions(true, true, true, true));
        var pose = new LivePreviewComposition.PhotoPose(12, -10, 150, true, 42);
        var request = photoConfirmation(area, "image/png", List.of(new LivePreviewPurchases.Adjustment(0, 0, pose)));
        String reference = purchases.confirm(STORE, request, TOKEN);
        String id = LivePreviewPurchases.artifact(reference);
        when(rule.getLivePreviewFacesJson()).thenReturn(new LivePreviewComposition(List.of(
                LivePreviewComposition.ofLegacy(preview, "Different face").faces().getFirst())).toJson());

        purchases.reconcile(STORE, ORDER, order(line(FIRST, "", reference, ORIGINAL)), Instant.now());
        assertThat(boundItems).containsEntry(id, FIRST);
        var snapshot = json.readTree(snapshots.get(id));
        assertThat(snapshot.at("/faces/0/name").asText()).isEqualTo("Photo");
        assertThat(snapshot.at("/photos/0/id").asText()).isEqualTo(ORIGINAL);
        assertThat(snapshot.at("/photos/0/pose")).isEqualTo(json.valueToTree(pose));
        assertThat(snapshot.at("/originals/0/id").asText()).isEqualTo(ORIGINAL);
        assertThat(snapshot.at("/texts").isEmpty()).isTrue();
    }

    @Test
    void rejectsDisallowedAndOutOfBoundsAdjustments() throws Exception {
        var locked = photoArea(new LivePreviewComposition.PhotoPermissions(false, true, false, false));
        for (var pose : List.of(new LivePreviewComposition.PhotoPose(1, 0, 100, false, 0),
                new LivePreviewComposition.PhotoPose(0, 0, 201, false, 0),
                new LivePreviewComposition.PhotoPose(0, 0, 100, true, 0),
                new LivePreviewComposition.PhotoPose(0, 0, 100, false, -1))) {
            var request = photoConfirmation(locked, "image/jpeg", List.of(new LivePreviewPurchases.Adjustment(0, 0, pose)));
            assertThatThrownBy(() -> purchases.confirm(STORE, request, TOKEN))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        }
        assertThat(snapshots).isEmpty();
    }

    @Test
    void keepsPdfAsAnOriginalAndRejectsAnAdjustmentToIt() throws Exception {
        var area = photoArea(new LivePreviewComposition.PhotoPermissions(true, true, true, true));
        var request = photoConfirmation(area, "application/pdf", List.of());
        String id = LivePreviewPurchases.artifact(purchases.confirm(STORE, request, TOKEN));
        var snapshot = json.readTree(snapshots.get(id));
        assertThat(snapshot.at("/originals/0/id").asText()).isEqualTo(ORIGINAL);
        assertThat(snapshot.has("photos")).isFalse();
        var forged = photoConfirmation(area, "application/pdf",
                List.of(new LivePreviewPurchases.Adjustment(0, 0, LivePreviewComposition.PhotoPose.DEFAULT)));
        assertThatThrownBy(() -> purchases.confirm(STORE, forged, TOKEN))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    private LivePreviewPurchases.Confirmation photoConfirmation(LivePreviewComposition.Area area, String type,
                                                                 List<LivePreviewPurchases.Adjustment> adjustments) {
        var face = new LivePreviewComposition.Face("Photo", preview.imageId(), preview.imageUrl(), List.of(area));
        when(rule.getLivePreviewFacesJson()).thenReturn(new LivePreviewComposition(List.of(face)).toJson());
        when(jdbc.queryForList(contains("join buyer_upload_sessions"), eq(String.class), eq(ORIGINAL), eq(STORE),
                eq(PRODUCT), eq(9L), eq(LivePreviewPurchases.digest(TOKEN)), any(Timestamp.class), any(Timestamp.class)))
                .thenReturn(List.of(ORIGINAL));
        when(jdbc.queryForList(contains("select content_type"), eq(String.class), eq(STORE),
                eq(PRODUCT), eq(9L), eq(ORIGINAL))).thenReturn(List.of(type));
        var fields = rule.getFields().stream().map(FieldResponse::from).toList();
        return new LivePreviewPurchases.Confirmation(PRODUCT, VARIANT, LivePreviewPurchases.revision(List.of(face), fields),
                Map.of("_ncf_file_9", "NCF-FILE:" + ORIGINAL), adjustments);
    }

    private static LivePreviewComposition.Area photoArea(LivePreviewComposition.PhotoPermissions permission) {
        return new LivePreviewComposition.Area(9L, 10, 20, 70, 40, null, null, null, null, null, null, permission);
    }

    @Test
    void bindsEachOfTwoIdenticalVariantsToItsOwnLongOrderLineAndKeepsTheConfirmedTemplate() throws Exception {
        when(jdbc.queryForList(contains("join buyer_upload_sessions"), eq(String.class), eq(ORIGINAL), eq(STORE),
                eq(PRODUCT), eq(9L), anyString(), any(Timestamp.class), any(Timestamp.class))).thenReturn(List.of(ORIGINAL));
        String first = confirm("Ana", ORIGINAL);
        String second = confirm("Bia", null);
        assertThat(first).isNotEqualTo(second);
        var itemA = line(FIRST, "Ana", first, ORIGINAL);
        var itemB = line(SECOND, "Bia", second, null);
        var order = order(itemA, itemB);

        when(rule.getLivePreview()).thenReturn(new LivePreview(99L, "https://cdn.example.test/edited.jpg", 8L, 0, 0, 30, 30));
        purchases.reconcile(STORE, ORDER, order, Instant.now());
        purchases.reconcile(STORE, ORDER, order, Instant.now());

        String firstId = LivePreviewPurchases.artifact(first);
        String secondId = LivePreviewPurchases.artifact(second);
        assertThat(boundItems).containsExactlyInAnyOrderEntriesOf(Map.of(firstId, FIRST, secondId, SECOND));
        assertThat(media.composition(STORE, new ProductionItemService.Key(ORDER, FIRST), itemA)).isEqualTo(firstId);
        assertThat(media.composition(STORE, new ProductionItemService.Key(ORDER, SECOND), itemB)).isEqualTo(secondId);
        assertThat(media.composition(STORE, new ProductionItemService.Key(ORDER, SECOND), itemA)).isNull();
        assertThat(media.composition(11L, new ProductionItemService.Key(ORDER, FIRST), itemA)).isNull();
        assertThat(json.readTree(snapshots.get(firstId)).at("/faces/0/imageUrl").asText()).isEqualTo(preview.imageUrl());
        assertThat(json.readTree(snapshots.get(firstId)).at("/originals/0/id").asText()).isEqualTo(ORIGINAL);
        assertThat(json.readTree(snapshots.get(secondId)).at("/texts/0/value").asText()).isEqualTo("Bia");
        verify(jdbc, times(2)).update(contains("update live_preview_purchases set order_id="), eq(ORDER), anyLong(),
                any(Timestamp.class), eq(STORE), anyString());
    }

    @Test
    void refusesReusedReferencesAndSwappedAnswersBeforeBindingEitherLine() {
        String first = confirm("Ana", null);
        String second = confirm("Bia", null);
        purchases.reconcile(STORE, ORDER, order(line(FIRST, "Ana", first, null), line(SECOND, "Ana", first, null)), Instant.now());
        purchases.reconcile(STORE, ORDER, order(line(FIRST, "Ana", second, null), line(SECOND, "Bia", first, null)), Instant.now());
        assertThat(boundItems).isEmpty();
    }

    @Test
    void validatesConfiguredTextBeforeStoringAndAllowsAnEmptyOptionalAnswer() throws Exception {
        rule.getFields().getFirst().setValidationPattern("[A-Z]{2}[0-9]{3}");

        assertThatThrownBy(() -> confirm("aa123", null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThat(snapshots).isEmpty();
        String valid = LivePreviewPurchases.artifact(confirm("Código AB123", null));
        String optional = LivePreviewPurchases.artifact(confirm("", null));

        assertThat(json.readTree(snapshots.get(valid)).at("/texts/0/value").asText()).isEqualTo("Código AB123");
        assertThat(json.readTree(snapshots.get(optional)).at("/texts/0/value").asText()).isEmpty();
    }

    @Test
    void refusesAStaleTemplateOrAnOriginalFromAnotherSession() {
        assertThatThrownBy(() -> purchases.confirm(STORE,
                new LivePreviewPurchases.Confirmation(PRODUCT, VARIANT, "stale", Map.of("Nome", "Ana")), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> confirm("Ana", ORIGINAL))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThat(snapshots).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("storefrontPatternCases")
    void appliesTheStorefrontPatternRules(String pattern, String value, boolean accepted) {
        rule.getFields().getFirst().setValidationPattern(pattern);
        if (accepted) {
            assertThat(LivePreviewPurchases.artifact(confirm(value, null))).isNotNull();
        } else {
            assertThatThrownBy(() -> confirm(value, null))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
            assertThat(snapshots).isEmpty();
        }
    }

    static List<Arguments> storefrontPatternCases() {
        return List.of(
                Arguments.of("^Ana\\sMaria$", "Ana\u00A0Maria", true),
                Arguments.of("^Ana[+\\s]Maria$", "Ana\uFEFFMaria", true),
                Arguments.of("^Ana\\sMaria$", "Ana\u0085Maria", false),
                Arguments.of("^Ana[\\S]Maria$", "Ana\u0085Maria", true),
                Arguments.of("^Ana\\SMaria$", "Ana\u00A0Maria", false),
                Arguments.of("^Ana[^\\s]Maria$", "Ana\u00A0Maria", false),
                Arguments.of("^Ana\\\\sMaria$", "Ana\\sMaria", true),
                Arguments.of("^Ana\\wMaria$", "AnaéMaria", false),
                Arguments.of("^[A-Z&&\\s]+$", "A&B", true),
                Arguments.of("^[A-Z&&\\s]+$", "ANA MARIA", true),
                Arguments.of("^[A-Z&&\\s]+$", "A!B", false),
                Arguments.of("^[^&&]+$", "A&B", false),
                Arguments.of("^[\\]&&]+$", "]&", true),
                Arguments.of("^[\\]&&]+$", "A", false),
                Arguments.of("^[A-Z[&&]+$", "A[&B", true),
                Arguments.of("^[A-Z[&&]+$", "a", false),
                Arguments.of("^[A-Z]+&&[A-Z]+$", "A&&B", true),
                Arguments.of("^[A-Z]+&&[A-Z]+$", "A&B", false));
    }

    private String confirm(String text, String original) {
        var props = new HashMap<>(Map.of("Nome", text));
        if (original != null) props.put("_ncf_file_9", "NCF-FILE:" + original);
        return purchases.confirm(STORE, new LivePreviewPurchases.Confirmation(PRODUCT, VARIANT,
                LivePreviewPurchases.revision(LivePreviewPurchases.visibleFaces(rule, Set.of(8L)),
                        rule.getFields().stream().map(FieldResponse::from).toList()), props), TOKEN);
    }

    private JsonNode order(JsonNode... lines) {
        var order = json.createObjectNode();
        var items = order.putArray("products");
        for (var line : lines) items.add(line);
        return order;
    }

    private com.fasterxml.jackson.databind.node.ObjectNode line(long id, String text, String reference, String original) {
        var line = json.createObjectNode().put("id", id).put("product_id", PRODUCT).put("variant_id", VARIANT);
        var props = line.putArray("properties");
        props.addObject().put("name", "Nome").put("value", text);
        props.addObject().put("name", LivePreviewPurchases.PROPERTY).put("value", reference);
        if (original != null) props.addObject().put("name", "_ncf_file_9").put("value", "NCF-FILE:" + original);
        return line;
    }

    private static PersonalizationField field(long id, String label, FieldType type) {
        var field = new PersonalizationField();
        ReflectionTestUtils.setField(field, "id", id);
        field.setLabel(label);
        field.setFieldType(type);
        return field;
    }
}
