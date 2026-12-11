package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.FieldResponse.ImageOptionResponse;
import br.com.nuvemcustomfields.dto.ImageOption;
import br.com.nuvemcustomfields.entity.PersonalizationField;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProductionMediaService {
    public record Choice(String field, String label, String imageId) {}

    private static final Pattern IMAGE_KEY = Pattern.compile("_ncf_image_([1-9][0-9]{0,18})");
    private static final Pattern IMAGE_REF = Pattern.compile("v1\\.([a-f0-9-]{36})\\.([A-Za-z0-9_-]{43})");

    private final JdbcTemplate jdbc;
    private final OptionImageStorage storage;
    private final NuvemshopProperties properties;

    public ProductionMediaService(JdbcTemplate jdbc, OptionImageStorage storage, NuvemshopProperties properties) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.properties = properties;
    }

    public ImageOptionResponse describe(PersonalizationField field, ImageOption image, ImageOptionResponse response) {
        Instant now = Instant.now();
        var rule = field.getRule();
        jdbc.update("""
                update personalization_images set production_retain_until=?
                where id=? and store_id=? and state='READY'
                and (production_retain_until is null or production_retain_until<?)
                """, Timestamp.from(now.plus(BuyerUploadPolicy.TEMPORARY_RETENTION)), image.id(), rule.getStoreId(),
                Timestamp.from(now.plusSeconds(12 * 3600)));
        if (!rule.isVariantRestricted()) {
            return response.withProductionReference(reference(rule.getStoreId(), rule.getProductId(), 0,
                    field.getId(), response.label(), OrderPersonalization.propertyName(field.getLabel()), image.id()), Map.of());
        }
        Map<Long, String> variants = new LinkedHashMap<>();
        for (long variant : rule.getVariantIds()) {
            variants.put(variant, reference(rule.getStoreId(), rule.getProductId(), variant, field.getId(),
                    response.label(), OrderPersonalization.propertyName(field.getLabel()), image.id()));
        }
        return response.withProductionReference(null, variants);
    }

    public List<Choice> choices(long storeId, JsonNode line, Instant createdAt) {
        var values = properties(line);
        var choices = new ArrayList<Choice>();
        long product = line.path("product_id").asLong();
        long variant = line.path("variant_id").asLong();
        if (product <= 0 || variant <= 0) return List.of();

        for (var entry : values.entrySet()) {
            var key = IMAGE_KEY.matcher(entry.getKey());
            var ref = IMAGE_REF.matcher(entry.getValue());
            if (!key.matches() || !ref.matches()) continue;
            long field;
            try {
                field = Long.parseLong(key.group(1));
            } catch (NumberFormatException ex) {
                continue;
            }
            String image = ref.group(1);
            for (var answer : values.entrySet()) {
                if (answer.getKey().startsWith("_")) continue;
                if (matches(entry.getValue(), storeId, product, variant, field, answer, image)
                        || matches(entry.getValue(), storeId, product, 0, field, answer, image)) {
                    jdbc.update("""
                            update personalization_images set production_retain_until=?
                            where id=? and store_id=? and state='READY'
                            and (production_retain_until is null or production_retain_until<?)
                            """, Timestamp.from(createdAt.plus(BuyerUploadPolicy.ORDER_RETENTION)), image, storeId,
                            Timestamp.from(createdAt.plus(BuyerUploadPolicy.ORDER_RETENTION)));
                    var exists = jdbc.queryForList(
                            "select id from personalization_images where store_id=? and id=? and state='READY'",
                            String.class, storeId, image);
                    choices.add(new Choice(answer.getKey(), answer.getValue(), exists.isEmpty() ? null : image));
                    break;
                }
            }
        }
        return List.copyOf(choices);
    }

    public String composition(long storeId, ProductionItemService.Key item, JsonNode line) {
        String id = LivePreviewPurchases.artifact(LivePreviewPurchases.uniqueProperty(line, LivePreviewPurchases.PROPERTY));
        if (id == null) return null;
        var confirmed = jdbc.queryForList("""
                select id from live_preview_purchases where store_id=? and order_id=? and item_id=? and id=?
                and expires_at>current_timestamp(6)
                """, String.class, storeId, item.orderId(), item.itemId(), id);
        if (!confirmed.isEmpty()) return confirmed.getFirst();
        return jdbc.queryForList("""
                select c.artifact_id from production_order_compositions c join buyer_uploads u
                on u.id=c.artifact_id and u.store_id=c.store_id and u.order_id=c.order_id and u.order_item_id=c.item_id
                where c.store_id=? and c.order_id=? and c.item_id=? and c.artifact_id=?
                and u.state='ORDERED' and u.expires_at>current_timestamp(6)
                """, String.class, storeId, item.orderId(), item.itemId(), id)
                .stream().findFirst().orElse(null);
    }

    boolean retainPreviewOption(long store, long product, long variant, long field, String label,
                                String property, String image, String token) {
        if (token == null || !storage.enabled() || !matches(token, store, product, variant, field, Map.entry(property, label), image)) {
            return false;
        }
        var ready = jdbc.queryForList("""
                select i.id from personalization_images i join personalization_image_references r
                  on r.image_id=i.id and r.store_id=i.store_id
                where i.store_id=? and i.id=? and i.state='READY'
                  and r.owner_type='FIELD' and r.owner_id=? and r.product_id=?
                """, String.class, store, image, field, product);
        if (ready.isEmpty()) return false;
        retainPreviewOptionUntil(store, image, Instant.now().plus(BuyerUploadPolicy.TEMPORARY_RETENTION));
        return true;
    }

    void retainPreviewOptionUntil(long store, String image, Instant expiry) {
        var until = Timestamp.from(expiry);
        jdbc.update("""
                update personalization_images set production_retain_until=?
                where id=? and store_id=? and state='READY'
                and (production_retain_until is null or production_retain_until<?)
                """, until, image, store, until);
    }

    public InputStream open(long storeId, String image) {
        var rows = jdbc.queryForList("""
                select bucket,preview_key from personalization_images
                where id=? and store_id=? and state='READY'
                """, image, storeId);
        if (!storage.enabled() || rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var row = rows.getFirst();
        return storage.read((String) row.get("bucket"), (String) row.get("preview_key"));
    }

    private boolean matches(String token, long store, long product, long variant, long field,
                            Map.Entry<String, String> answer, String image) {
        String expected = reference(store, product, variant, field, answer.getValue(), answer.getKey(), image);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    private String reference(long store, long product, long variant, long field, String label, String property, String image) {
        String material = "ncf-production-image:v1:" + store + ":" + product + ":" + variant + ":" + field
                + ":" + image + ":" + property.length() + ":" + property + ":" + label;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.clientSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "v1." + image + "." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(material.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, String> properties(JsonNode line) {
        Map<String, String> values = new LinkedHashMap<>();
        JsonNode raw = line.path("properties");
        if (raw.isObject()) raw.fields().forEachRemaining(entry -> values.put(entry.getKey(), entry.getValue().asText()));
        if (raw.isArray()) for (var field : raw) {
            values.put(field.path("name").asText(field.path("key").asText()), field.path("value").asText());
        }
        return values;
    }
}
