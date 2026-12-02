package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.FieldResponse;
import br.com.nuvemcustomfields.entity.FieldType;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Face;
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
    public static final String PROPERTY = "_ncf_composition_v1";
    private static final ObjectMapper REVISION_JSON = new ObjectMapper();
    // ECMAScript WhiteSpace + LineTerminator. Java's Unicode White_Space differs at U+0085 and U+FEFF.
    private static final String STOREFRONT_WHITESPACE =
            "\\x09-\\x0D\\x20\\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF";
    private static final Pattern REFERENCE = Pattern.compile(
            "NCF-FILE:([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})");

    public record Confirmation(long productId, long variantId, String revision, Map<String, String> properties) {}
    record Text(long fieldId, String property, String value) {}
    record Original(long fieldId, String id) {}
    record Snapshot(int version, List<Face> faces, List<Text> texts, List<Original> originals) {}
    private record OrderedLine(long itemId, long productId, long variantId, String artifact, Map<String, String> properties) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final StoreRepository stores;
    private final LivePreviewService previews;
    private final PlanLimitService limits;

    public LivePreviewPurchases(JdbcTemplate jdbc, ObjectMapper json, StoreRepository stores,
                                LivePreviewService previews, PlanLimitService limits) {
        this.jdbc = jdbc;
        this.json = json;
        this.stores = stores;
        this.previews = previews;
        this.limits = limits;
    }

    public static List<Face> visibleFaces(PersonalizationRule rule, Set<Long> textFields) {
        if (rule.getLivePreviewFacesJson() != null) {
            try {
                return LivePreviewComposition.fromJson(rule.getLivePreviewFacesJson()).visible(textFields,
                        rule.isVariantRestricted() ? Set.copyOf(rule.getVariantIds()) : null);
            } catch (IllegalArgumentException invalid) {
                return List.of();
            }
        }
        var legacy = rule.getLivePreview();
        return legacy != null && legacy.valid() && textFields.contains(legacy.fieldId())
                ? LivePreviewComposition.ofLegacy(legacy, "").faces() : List.of();
    }

    public static String revision(List<Face> faces, List<FieldResponse> fields) {
        var areaFields = faces.stream().flatMap(face -> face.areas().stream()).map(LivePreviewComposition.Area::fieldId)
                .collect(Collectors.toSet());
        var contract = fields.stream().filter(field -> field.id() != null)
                .filter(field -> areaFields.contains(field.id()) || field.fieldType() == FieldType.FILE_UPLOAD)
                .sorted(Comparator.comparing(FieldResponse::id))
                .map(field -> List.of(field.id().toString(), field.propertyName(), Boolean.toString(field.required()),
                        String.valueOf(field.maxLength()), String.valueOf(field.validationPattern())))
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
        var rule = previews.requireRule(store, request.productId());
        if (!rule.isEnabled() || (rule.isVariantRestricted() && !rule.getVariantIds().contains(request.variantId()))) {
            throw invalid();
        }
        var fields = limits.storefrontFields(store, rule.getFields());
        var faces = visibleFaces(rule, fields.stream().filter(field -> field.getFieldType() == FieldType.TEXT)
                .map(PersonalizationField::getId).collect(Collectors.toSet()));
        var contract = fields.stream().filter(field -> field.getFieldType() == FieldType.TEXT
                || field.getFieldType() == FieldType.FILE_UPLOAD).map(FieldResponse::from).toList();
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

        var areaFields = faces.stream().flatMap(face -> face.areas().stream()).map(LivePreviewComposition.Area::fieldId)
                .collect(Collectors.toSet());
        var texts = textValues(fields, areaFields, request.properties());
        var originals = originals(storeId, request, fields, uploadSession, now);
        var selectedFaces = faces.stream().map(face -> face.forVariant(request.variantId())).toList();
        var snapshot = new Snapshot(1, selectedFaces, texts, originals);
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                insert into live_preview_purchases (id,store_id,product_id,variant_id,snapshot,created_at,expires_at)
                values (?,?,?,?,?,?,?)
                """, id, storeId, request.productId(), request.variantId(), encode(snapshot), Timestamp.from(now),
                Timestamp.from(now.plus(BuyerUploadPolicy.TEMPORARY_RETENTION)));
        return "NCF-FILE:" + id;
    }

    private static List<Text> textValues(List<PersonalizationField> fields, Set<Long> areaFields, Map<String, String> properties) {
        var texts = new ArrayList<Text>();
        for (var field : fields) {
            if (!areaFields.contains(field.getId())) continue;
            String property = OrderPersonalization.propertyName(field.getLabel());
            String text = properties.getOrDefault(property, "");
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
        if (candidate.isEmpty() || !matches(decode(candidate.getFirst()), line.properties())) return;
        var existing = jdbc.queryForList("""
                select id from live_preview_purchases where store_id=? and order_id=? and item_id=?
                """, String.class, storeId, orderId, line.itemId());
        if (!existing.isEmpty()) return;
        jdbc.update("""
                update live_preview_purchases set order_id=?,item_id=?,expires_at=?
                where store_id=? and id=? and order_id is null
                """, orderId, line.itemId(), Timestamp.from(expiry), storeId, line.artifact());
    }

    private static void countReference(Map<String, Integer> counts, JsonNode property) {
        String id = artifact(property.asText(""));
        if (id != null) counts.merge(id, 1, Integer::sum);
    }

    private static boolean matches(Snapshot snapshot, Map<String, String> properties) {
        if (snapshot.texts().stream().anyMatch(text -> !text.value().equals(properties.getOrDefault(text.property(), "")))) return false;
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

    private static String digest(String value) {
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
