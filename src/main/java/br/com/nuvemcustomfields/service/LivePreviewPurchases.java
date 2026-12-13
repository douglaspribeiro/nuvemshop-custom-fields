package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Face;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.PhotoPose;
import com.fasterxml.jackson.annotation.JsonInclude;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.entity.PersonalizationRule;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LivePreviewPurchases {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    public static final String PROPERTY = "_ncf_composition_v1";
    private static final ObjectMapper REVISION_JSON = new ObjectMapper();
    // ECMAScript WhiteSpace + LineTerminator. Java's Unicode White_Space differs at U+0085 and U+FEFF.
    private static final String STOREFRONT_WHITESPACE =
            "\\x09-\\x0D\\x20\\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF";
    private static final Pattern REFERENCE = Pattern.compile(
            "NCF-FILE:([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})");

    public record Confirmation(long productId, long variantId, String revision, Map<String, String> properties,
                               List<Adjustment> adjustments) {
        public Confirmation(long productId, long variantId, String revision, Map<String, String> properties) {
            this(productId, variantId, revision, properties, List.of());
        }
    }

    public record Adjustment(int face, int area, PhotoPose pose) {}
    record Photo(int face, int area, long fieldId, String id, PhotoPose pose,
                 @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean optionImage) {}
    record OptionAnswer(long fieldId, String property, String label, String reference) {}
    private record Position(int face, int area) {}
    record Text(long fieldId, String property, String value) {}
    record Original(long fieldId, String id) {}
    record Snapshot(int version, List<Face> faces, List<Text> texts, List<Original> originals,
                    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Photo> photos,
                    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<OptionAnswer> options) {
        Snapshot(int version, List<Face> faces, List<Text> texts, List<Original> originals) {
            this(version, faces, texts, originals, List.of(), List.of());
        }

        Snapshot {
            if (photos == null) photos = List.of();
            if (options == null) options = List.of();
        }
    }
    private record OrderedLine(long itemId, long productId, long variantId, String artifact, Map<String, String> properties) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final StoreRepository stores;
    private final LivePreviewService previews;
    private final PlanLimitService limits;
    private final ProductionMediaService media;

    public LivePreviewPurchases(JdbcTemplate jdbc, ObjectMapper json, StoreRepository stores,
                                LivePreviewService previews, PlanLimitService limits, ProductionMediaService media) {
        this.jdbc = jdbc;
        this.json = json;
        this.stores = stores;
        this.previews = previews;
        this.limits = limits;
        this.media = media;
    }

    public static List<Face> visibleFaces(PersonalizationRule rule, Set<Long> textFields) {
        return visibleFaces(rule, textFields, Set.of());
    }

    public static List<Face> visibleFaces(PersonalizationRule rule, Set<Long> textFields, Set<Long> photoFields) {
        return visibleFaces(rule, textFields, photoFields, Set.of());
    }

    public static List<Face> visibleFaces(PersonalizationRule rule, Set<Long> textFields, Set<Long> photoFields, Set<Long> optionFields) {
        if (rule.getLivePreviewFacesJson() != null) {
            try {
                return LivePreviewComposition.fromJson(rule.getLivePreviewFacesJson()).visible(textFields, photoFields, optionFields,
                        rule.isVariantRestricted() ? Set.copyOf(rule.getVariantIds()) : null);
            } catch (IllegalArgumentException invalid) {
                return List.of();
            }
        }
        var legacy = rule.getLivePreview();
        return legacy != null && legacy.valid() && textFields.contains(legacy.fieldId())
                ? LivePreviewComposition.ofLegacy(legacy, "").faces() : List.of();
    }

    public static Set<Long> photoFieldIds(List<FieldResponse> fields) {
        return fields.stream().filter(field -> field.id() != null && field.fieldType() == FieldType.FILE_UPLOAD
                        && LivePreviewService.acceptsPhotoFormats(String.join(",", field.options())))
                .map(FieldResponse::id).collect(Collectors.toSet());
    }

    public static Set<Long> optionFieldIds(List<FieldResponse> fields) {
        return fields.stream().filter(field -> field.id() != null && field.fieldType() == FieldType.IMAGE_SELECT
                        && !field.imageOptions().isEmpty())
                .map(FieldResponse::id).collect(Collectors.toSet());
    }

    public static String revision(List<Face> faces, List<FieldResponse> fields) {
        var areaFields = faces.stream().flatMap(face -> face.areas().stream()).map(LivePreviewComposition.Area::fieldId)
                .collect(Collectors.toSet());
        var photoFields = faces.stream().flatMap(face -> face.areas().stream()).filter(area -> area.photo() != null)
                .map(LivePreviewComposition.Area::fieldId).collect(Collectors.toSet());
        var contract = fields.stream().filter(field -> field.id() != null)
                .filter(field -> areaFields.contains(field.id()) || field.fieldType() == FieldType.FILE_UPLOAD)
                .sorted(Comparator.comparing(FieldResponse::id))
                .map(field -> {
                    var entry = new ArrayList<>(List.of(field.id().toString(), field.propertyName(),
                            Boolean.toString(field.required()), String.valueOf(field.maxLength()),
                            String.valueOf(field.validationPattern())));
                    if (photoFields.contains(field.id())) {
                        entry.add(String.join(",", field.options()));
                        if (field.fieldType() == FieldType.IMAGE_SELECT) {
                            for (var option : field.imageOptions()) {
                                entry.add(option.label());
                                entry.add(option.imageUrl());
                            }
                        }
                    }
                    return entry;
                })
                .toList();
        try {
            return digest(new LivePreviewComposition(faces).toJson() + REVISION_JSON.writeValueAsString(contract));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException(error);
        }
    }

    @Transactional
    public String confirm(long storeId, Confirmation request, String uploadSession) {
        if (request.productId() <= 0 || request.variantId() <= 0 || request.properties() == null
                || request.properties().size() > 100 || request.properties().entrySet().stream().anyMatch(entry ->
                    entry.getKey().length() > 255 || entry.getValue() == null || entry.getValue().length() > 4096)) {
            throw invalid();
        }
        var store = stores.findActiveByStoreIdForUpdate(storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!OrderProductionService.allowed(store)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var flags = releaseFlags.storefront();
        if (!flags.production()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var rule = previews.requireRule(store, request.productId());
        if (!rule.isEnabled() || (rule.isVariantRestricted() && !rule.getVariantIds().contains(request.variantId()))) {
            throw invalid();
        }
        var fields = limits.storefrontFields(store, rule.getFields()).stream()
                .filter(field -> flags.conditions() || !FieldVisibilityConditions.configured(field))
                .filter(field -> field.getFieldType() != FieldType.FILE_UPLOAD
                        || !BuyerUploadService.effectiveFormats(field.getOptionsText(), flags.uploadFormats()).isEmpty())
                .toList();
        int imageLimit = limits.imageOptionLimit(store.getEffectivePlan());
        var contract = fields.stream().filter(field -> field.getFieldType() == FieldType.TEXT
                || field.getFieldType() == FieldType.FILE_UPLOAD || field.getFieldType() == FieldType.IMAGE_SELECT)
                .map(field -> FieldResponse.from(field, imageLimit, store.getEffectivePlan(), (image, option) -> option,
                        field.getFieldType() == FieldType.FILE_UPLOAD && !flags.uploadFormats()
                                ? BuyerUploadService.effectiveFormats(field.getOptionsText(), false).stream().sorted().toList()
                                : null)).toList();
        var faces = visibleFaces(rule, fields.stream().filter(field -> field.getFieldType() == FieldType.TEXT)
                .map(PersonalizationField::getId).collect(Collectors.toSet()), photoFieldIds(contract), optionFieldIds(contract));
        if (faces.isEmpty() || !revision(faces, contract).equals(request.revision())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "live.preview.confirmation.changed");
        }
        Instant now = Instant.now();
        Long recent = jdbc.queryForObject("select count(*) from live_preview_purchases where store_id=? and created_at>?",
                Long.class, storeId, Timestamp.from(now.minusSeconds(3600)));
        Long pending = jdbc.queryForObject("select count(*) from live_preview_purchases where store_id=? and order_id is null",
                Long.class, storeId);
        if ((recent != null && recent >= 600) || (pending != null && pending >= 6_000)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }

        var areaFields = faces.stream().flatMap(face -> face.areas().stream()).filter(area -> area.photo() == null)
                .map(LivePreviewComposition.Area::fieldId).collect(Collectors.toSet());
        var texts = textValues(fields, areaFields, request.properties());
        var originals = originals(storeId, request, fields, uploadSession, now);
        var selectedFaces = faces.stream().map(face -> face.forVariant(request.variantId())).toList();
        var options = new ArrayList<OptionAnswer>();
        var optionSources = optionSources(storeId, rule, request, selectedFaces, fields, imageLimit, options);
        var photos = photos(storeId, request, selectedFaces, originals, fields, optionSources);
        var snapshot = new Snapshot(1, selectedFaces, texts, originals, photos, List.copyOf(options));
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                insert into live_preview_purchases (id,store_id,product_id,variant_id,snapshot,created_at,expires_at)
                values (?,?,?,?,?,?,?)
                """, id, storeId, request.productId(), request.variantId(), encode(snapshot), Timestamp.from(now),
                Timestamp.from(now.plus(BuyerUploadPolicy.TEMPORARY_RETENTION)));
        return "NCF-FILE:" + id;
    }

    private Map<Long, String> optionSources(long storeId, PersonalizationRule rule, Confirmation request, List<Face> faces,
                                             List<PersonalizationField> fields, int imageLimit, List<OptionAnswer> answers) {
        var linked = faces.stream().flatMap(face -> face.areas().stream())
                .filter(area -> area.photo() != null && area.photo().optionImage())
                .map(LivePreviewComposition.Area::fieldId).collect(Collectors.toSet());
        var sources = new HashMap<Long, String>();
        for (var field : fields) {
            if (!linked.contains(field.getId())) continue;
            String property = OrderPersonalization.propertyName(field.getLabel());
            String label = request.properties().getOrDefault(property, "");
            String reference = request.properties().get("_ncf_image_" + field.getId());
            if (label.isEmpty()) {
                if (field.isRequired() || reference != null) throw invalid();
                answers.add(new OptionAnswer(field.getId(), property, "", null));
                continue;
            }
            var option = field.imageOptions().stream().limit(imageLimit).filter(image -> image.label().equals(label))
                    .findFirst().orElseThrow(LivePreviewPurchases::invalid);
            long variant = rule.isVariantRestricted() ? request.variantId() : 0;
            if (!media.retainPreviewOption(storeId, request.productId(), variant, field.getId(), label, property, option.id(), reference)) {
                throw invalid();
            }
            sources.put(field.getId(), option.id());
            answers.add(new OptionAnswer(field.getId(), property, label, reference));
        }
        return sources;
    }

    private List<Photo> photos(long storeId, Confirmation request, List<Face> faces, List<Original> originals,
                               List<PersonalizationField> fields, Map<Long, String> optionSources) {
        var poses = new HashMap<Position, PhotoPose>();
        if (request.adjustments() != null) {
            if (request.adjustments().size() > LivePreviewComposition.MAX_FACES * LivePreviewComposition.MAX_AREAS) throw invalid();
            for (var adjustment : request.adjustments()) {
                if (adjustment == null || adjustment.pose() == null ||
                        poses.putIfAbsent(new Position(adjustment.face(), adjustment.area()), adjustment.pose()) != null) {
                    throw invalid();
                }
            }
        }
        var photoFields = faces.stream().flatMap(face -> face.areas().stream()).filter(area -> area.photo() != null && !area.photo().optionImage())
                .map(LivePreviewComposition.Area::fieldId).collect(Collectors.toSet());
        var allowedFormats = fields.stream().filter(field -> photoFields.contains(field.getId()))
                .collect(Collectors.toMap(PersonalizationField::getId, field -> BuyerUploadService.formats(field.getOptionsText())));
        var sources = new HashMap<Long, String>();
        for (var original : originals) {
            var formats = allowedFormats.get(original.fieldId());
            if (formats == null) continue;
            var types = jdbc.queryForList("""
                    select content_type from buyer_uploads where store_id=? and product_id=? and field_id=? and id=?
                    """, String.class, storeId, request.productId(), original.fieldId(), original.id());
            if (types.isEmpty() || !formats.contains(LivePreviewImages.format(types.getFirst()))) throw invalid();
            if (LivePreviewImages.isImage(types.getFirst())) sources.putIfAbsent(original.fieldId(), original.id());
        }

        var photos = new ArrayList<Photo>();
        for (int faceIndex = 0; faceIndex < faces.size(); faceIndex++) {
            var areas = faces.get(faceIndex).areas();
            for (int areaIndex = 0; areaIndex < areas.size(); areaIndex++) {
                var area = areas.get(areaIndex);
                if (area.photo() == null) continue;
                boolean optionImage = area.photo().optionImage();
                var source = (optionImage ? optionSources : sources).get(area.fieldId());
                if (source == null) continue;
                var pose = poses.remove(new Position(faceIndex, areaIndex));
                if (pose == null) pose = PhotoPose.DEFAULT;
                if (!pose.allowed(area.photo())) throw invalid();
                photos.add(new Photo(faceIndex, areaIndex, area.fieldId(), source, pose, optionImage));
            }
        }
        if (!poses.isEmpty()) throw invalid();
        return List.copyOf(photos);
    }

    private static List<Text> textValues(List<PersonalizationField> fields, Set<Long> areaFields, Map<String, String> properties) {
        var texts = new ArrayList<Text>();
        for (var field : fields) {
            if (!areaFields.contains(field.getId())) continue;
            String property = OrderPersonalization.propertyName(field.getLabel());
            String text = properties.getOrDefault(property, "");
            if (FieldVisibilityConditions.configured(field)) {
                var source = fields.stream().filter(candidate -> java.util.Objects.equals(candidate.getId(), field.getConditionSourceId())
                        && candidate.getFieldType() == FieldType.SELECT && !FieldVisibilityConditions.configured(candidate)).findFirst();
                if (source.isEmpty() || !java.util.Objects.equals(field.getConditionOption(),
                        properties.get(OrderPersonalization.propertyName(source.get().getLabel())))) {
                    if (!text.isBlank()) throw invalid();
                    continue;
                }
            }
            if ((field.isRequired() && text.isBlank())
                    || (field.getMaxLength() != null && text.length() > field.getMaxLength())
                    || !matchesPattern(field.getValidationPattern(), text)) {
                throw invalid();
            }
            texts.add(new Text(field.getId(), property, text));
        }
        return List.copyOf(texts);
    }

    private static boolean matchesPattern(String pattern, String text) {
        if (pattern == null || pattern.isBlank() || text.isBlank()) return true;
        try {
            return Pattern.compile(toJavaPattern(pattern)).matcher(new RegexInput(text, new int[]{100_000})).find();
        } catch (PatternSyntaxException legacyPattern) {
            // Keep the storefront behavior for invalid patterns in older configurations.
            return true;
        } catch (RegexBudgetExceeded | StackOverflowError excessiveBacktracking) {
            return false;
        }
    }

    private static String toJavaPattern(String pattern) {
        var source = new StringBuilder(pattern.length());
        boolean quoted = false;
        boolean inClass = false;
        for (int index = 0; index < pattern.length(); index++) {
            char character = pattern.charAt(index);
            if (character != '\\' || index + 1 == pattern.length()) {
                if (!quoted) {
                    // In RegExp without flags, '&' and an inner '[' are literal class members.
                    if (inClass && (character == '&' || character == '[')) source.append('\\');
                    if (character == '[') inClass = true;
                    if (character == ']') inClass = false;
                }
                source.append(character);
                continue;
            }
            char escape = pattern.charAt(++index);
            if (!quoted && (escape == 's' || escape == 'S')) {
                source.append(escape == 's' ? "[" : "[^").append(STOREFRONT_WHITESPACE).append(']');
            } else {
                source.append(character).append(escape);
                if (escape == 'Q') quoted = true;
                if (escape == 'E') quoted = false;
            }
        }
        return source.toString();
    }

    /** Caps work from persisted patterns on the public confirmation endpoint. */
    private record RegexInput(String text, int[] remainingReads) implements CharSequence {
        @Override public int length() { return text.length(); }

        @Override public char charAt(int index) {
            if (remainingReads[0]-- <= 0) throw new RegexBudgetExceeded();
            return text.charAt(index);
        }

        @Override public CharSequence subSequence(int start, int end) {
            return new RegexInput(text.substring(start, end), remainingReads);
        }
    }

    private static class RegexBudgetExceeded extends RuntimeException {}

    private List<Original> originals(long storeId, Confirmation request, List<PersonalizationField> fields,
                                     String session, Instant now) {
        List<Original> originals = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var field : fields) {
            if (field.getFieldType() != FieldType.FILE_UPLOAD) continue;
            String value = request.properties().getOrDefault("_ncf_file_" + field.getId(), "");
            if (value.isEmpty()) continue;
            if (session == null || !session.matches("[a-f0-9]{64}")) throw invalid();
            for (String reference : value.split("\\n", -1)) {
                String id = artifact(reference);
                if (id == null || !seen.add(id) || jdbc.queryForList("""
                        select u.id from buyer_uploads u join buyer_upload_sessions s
                        on s.store_id=u.store_id and s.session_hash=u.session_hash
                        where u.id=? and u.store_id=? and u.product_id=? and u.field_id=? and u.session_hash=?
                        and u.state='CART' and u.expires_at>? and s.expires_at>?
                        """, String.class, id, storeId, request.productId(), field.getId(), digest(session),
                        Timestamp.from(now), Timestamp.from(now)).isEmpty()) throw invalid();
                originals.add(new Original(field.getId(), id));
            }
        }
        return List.copyOf(originals);
    }

    /** The caller holds the store lock and obtained the order through the authenticated platform API. */
    void reconcile(long storeId, long orderId, JsonNode order, Instant createdAt) {
        Instant now = Instant.now();
        Instant expiry = createdAt.plus(BuyerUploadPolicy.ORDER_RETENTION);
        if (!expiry.isAfter(now) || createdAt.isAfter(now.plusSeconds(300))) return;

        var lines = new ArrayList<OrderedLine>();
        var counts = new HashMap<String, Integer>();
        var allLineIds = new HashMap<Long, Integer>();
        for (JsonNode line : order.path("products")) {
            long item = line.path("id").asLong();
            allLineIds.merge(item, 1, Integer::sum);
            var raw = line.path("properties");
            if (raw.isArray()) for (var entry : raw) {
                if (PROPERTY.equals(propertyName(entry))) countReference(counts, entry.path("value"));
            }
            if (raw.isObject()) countReference(counts, raw.path(PROPERTY));
            var properties = uniqueProperties(line);
            var ref = properties == null ? null : artifact(properties.get(PROPERTY));
            if (item > 0 && ref != null) {
                lines.add(new OrderedLine(item, line.path("product_id").asLong(), line.path("variant_id").asLong(), ref, properties));
            }
        }
        for (var line : lines) {
            if (counts.get(line.artifact()) == 1 && allLineIds.get(line.itemId()) == 1) {
                bind(storeId, orderId, line, createdAt, expiry);
            }
        }
    }

    private void bind(long storeId, long orderId, OrderedLine line, Instant createdAt, Instant expiry) {
        if (line.productId() <= 0 || line.variantId() <= 0) return;
        var candidate = jdbc.queryForList("""
                select snapshot from live_preview_purchases
                where store_id=? and id=? and product_id=? and variant_id=? and order_id is null
                and created_at<=? and expires_at>=?
                """, String.class, storeId, line.artifact(), line.productId(), line.variantId(),
                Timestamp.from(createdAt.plusSeconds(300)), Timestamp.from(createdAt));
        if (candidate.isEmpty()) return;
        var snapshot = decode(candidate.getFirst());
        if (!matches(snapshot, line.properties())) return;
        var existing = jdbc.queryForList("""
                select id from live_preview_purchases where store_id=? and order_id=? and item_id=?
                """, String.class, storeId, orderId, line.itemId());
        if (!existing.isEmpty()) return;
        int bound = jdbc.update("""
                update live_preview_purchases set order_id=?,item_id=?,expires_at=?
                where store_id=? and id=? and order_id is null
                """, orderId, line.itemId(), Timestamp.from(expiry), storeId, line.artifact());
        if (bound == 1) snapshot.photos().stream().filter(Photo::optionImage).map(Photo::id).distinct()
                .forEach(image -> media.retainPreviewOptionUntil(storeId, image, expiry));
    }

    private static void countReference(Map<String, Integer> counts, JsonNode property) {
        String id = artifact(property.asText(""));
        if (id != null) counts.merge(id, 1, Integer::sum);
    }

    private static boolean matches(Snapshot snapshot, Map<String, String> properties) {
        if (snapshot.texts().stream().anyMatch(text -> !text.value().equals(properties.getOrDefault(text.property(), "")))) return false;
        if (snapshot.options().stream().anyMatch(option -> !option.label().equals(properties.getOrDefault(option.property(), ""))
                || !java.util.Objects.equals(option.reference(), properties.get("_ncf_image_" + option.fieldId())))) return false;
        var originals = snapshot.originals().stream().collect(Collectors.groupingBy(Original::fieldId,
                Collectors.mapping(original -> "NCF-FILE:" + original.id(), Collectors.joining("\n"))));
        var expected = new HashMap<String, String>();
        originals.forEach((field, references) -> expected.put("_ncf_file_" + field, references));
        return expected.entrySet().stream().allMatch(entry -> entry.getValue().equals(properties.get(entry.getKey())))
                && properties.entrySet().stream().filter(entry -> entry.getKey().startsWith("_ncf_file_"))
                .allMatch(entry -> entry.getValue().equals(expected.getOrDefault(entry.getKey(), "")));
    }

    static String uniqueProperty(JsonNode line, String name) {
        var properties = uniqueProperties(line);
        return properties == null ? null : properties.get(name);
    }

    private static Map<String, String> uniqueProperties(JsonNode line) {
        var raw = line.path("properties");
        var properties = new LinkedHashMap<String, String>();
        if (raw.isObject()) raw.fields().forEachRemaining(entry -> properties.put(entry.getKey(), entry.getValue().asText("")));
        if (raw.isArray()) for (var entry : raw) {
            String name = propertyName(entry);
            if (name.isBlank()) continue;
            if (properties.putIfAbsent(name, entry.path("value").asText("")) != null) return null;
        }
        return properties;
    }

    private static String propertyName(JsonNode property) {
        return property.path("name").asText(property.path("key").asText(property.path("label").asText("")));
    }

    static String artifact(String reference) {
        if (reference == null) return null;
        var match = REFERENCE.matcher(reference);
        return match.matches() ? match.group(1) : null;
    }

    public String snapshot(long storeId, long orderId, long itemId, String id) {
        return jdbc.queryForList("""
                select snapshot from live_preview_purchases where store_id=? and order_id=? and item_id=? and id=?
                and expires_at>current_timestamp(6)
                """, String.class, storeId, orderId, itemId, id).stream().findFirst().orElse(null);
    }

    @Scheduled(fixedDelayString = "${buyer-uploads.cleanup-delay-ms:3600000}")
    @Transactional
    public void expire() {
        // Keep a grace period for delayed order webhooks and manual reprocessing.
        Instant now = Instant.now();
        jdbc.update("""
                delete from live_preview_purchases where expires_at<=?
                and (order_id is not null or expires_at<=?) order by expires_at limit 500
                """, Timestamp.from(now), Timestamp.from(now.minusSeconds(7 * 86_400L)));
    }

    private String encode(Snapshot snapshot) {
        try {
            return json.writeValueAsString(snapshot);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException(error);
        }
    }

    private Snapshot decode(String snapshot) {
        try {
            return json.readValue(snapshot, Snapshot.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException(error);
        }
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "live.preview.confirmation.invalid");
    }
}
