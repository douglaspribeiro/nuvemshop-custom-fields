package br.com.nuvemcustomfields.backup;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;

/**
 * Read/capture transport adapter for the six entities that have a documented route.
 * Writes are deliberately refused in this milestone: the restore engine (RC-3.4.1)
 * must land with preview/undo/reconciliation before any write path is opened, and the
 * restore flag stays off until then.
 *
 * <p>Known spike questions this adapter does not presume to answer (see
 * docs/backup/bal-01-spike.md): whether variants/images come embedded in the product
 * listing at scale (here they are fetched per product: N+1), the effective rate limit
 * and 429 shape, {@code updated_at} presence per entity, and image upload semantics.
 * Revision is synthesized as {@code updated_at + "#" + sha256(canonical fields/links)}
 * because the API exposes no ETag/CAS precondition.
 */
public final class NuvemshopBackupPlatform implements BackupPlatform {

    /** HTTP seam so capture parsing is testable offline with a fake transport. */
    public interface Transport {
        record Response(JsonNode body, String nextPage) { }

        /** GET a collection/single path under /v1/{storeId}; page is 1-based. */
        Response get(String path, int page, int perPage);

        /** Download media bytes from an absolute https URL (SSRF-guarded by caller). */
        byte[] getBytes(URI url, long maxBytes);
    }

    /** Platform said 429; caller pauses this store and keeps its cursor. */
    public static final class Throttled extends RuntimeException {
        private final Duration retryAfter;

        public Throttled(Duration retryAfter) {
            super("backup API throttled");
            this.retryAfter = retryAfter == null || retryAfter.isNegative() || retryAfter.isZero()
                    ? Duration.ofSeconds(60) : retryAfter;
        }

        public Duration retryAfter() {
            return retryAfter;
        }
    }

    /** Platform answered 401/403: scope/token problem, capture must declare partial. */
    public static final class Forbidden extends RuntimeException {
        public Forbidden(String message) {
            super(message);
        }
    }

    private static final List<String> LOCALES = List.of("pt", "es", "en");

    private final Installation installation;
    private final boolean active;
    private final Set<String> grantedScopes;
    private final Transport transport;
    private final int pageSize;
    private final long maxMediaBytes;
    private final Runnable beforeRequest;
    private final Map<String, String> parentProductByRef = new ConcurrentHashMap<>();
    private volatile List<String> productIds;

    public NuvemshopBackupPlatform(Installation installation, boolean active, Set<String> grantedScopes,
                                   Transport transport, int pageSize, long maxMediaBytes,
                                   Runnable beforeRequest) {
        this.installation = installation;
        this.active = active;
        this.grantedScopes = grantedScopes == null ? Set.of() : Set.copyOf(grantedScopes);
        this.transport = transport;
        this.pageSize = pageSize <= 0 ? 200 : Math.min(pageSize, 200);
        this.maxMediaBytes = maxMediaBytes <= 0 ? 20L * 1024 * 1024 : maxMediaBytes;
        this.beforeRequest = beforeRequest == null ? () -> { } : beforeRequest;
    }

    @Override
    public Installation installation() {
        return installation;
    }

    @Override
    public boolean active() {
        return active;
    }

    @Override
    public Capability capability(Entity entity, Action action) {
        var contract = NuvemshopBackupContract.forEntity(entity);
        var documented = contract.documentedCapability(action, grantedScopes);
        // Localized fields are flattened as name.pt / name.es / name.en during capture.
        java.util.Set<String> fields = new java.util.HashSet<>();
        for (String field : documented.fields()) {
            fields.add(field);
            for (String locale : LOCALES) fields.add(field + "." + locale);
        }
        return new Capability(documented.supported(), documented.writeMode(), fields,
                documented.links(), documented.media());
    }

    @Override
    public Page readPage(Entity entity, String cursor) {
        var contract = NuvemshopBackupContract.forEntity(entity);
        if (contract.route(Action.READ).isEmpty()) {
            throw new IllegalStateException("No documented route for " + entity);
        }
        return switch (entity) {
            case VARIANT, PRODUCT_IMAGE -> readNestedPage(entity, cursor);
            default -> {
                int page = cursor == null ? 1 : Integer.parseInt(cursor);
                Transport.Response response = get(collectionPath(entity), page);
                List<Item> items = new ArrayList<>();
                for (JsonNode node : array(response.body())) {
                    items.add(toItem(entity, node, null));
                }
                yield new Page(items, response.nextPage());
            }
        };
    }

    /** Variants/images are nested under products; cursor is the product index. */
    private Page readNestedPage(Entity entity, String cursor) {
        List<String> ids = productIds();
        int index = cursor == null ? 0 : Integer.parseInt(cursor);
        if (index >= ids.size()) return new Page(List.of(), null);
        String productId = ids.get(index);
        String path = "/products/" + productId + (entity == Entity.VARIANT ? "/variants" : "/images");
        List<Item> items = new ArrayList<>();
        int page = 1;
        String next;
        do {
            Transport.Response response = get(path, page);
            for (JsonNode node : array(response.body())) {
                items.add(toItem(entity, node, productId));
            }
            next = response.nextPage();
            page = next == null ? -1 : Integer.parseInt(next);
        } while (next != null);
        return new Page(items, index + 1 < ids.size() ? String.valueOf(index + 1) : null);
    }

    private List<String> productIds() {
        List<String> cached = productIds;
        if (cached != null) return cached;
        synchronized (this) {
            if (productIds != null) return productIds;
            List<String> ids = new ArrayList<>();
            int page = 1;
            String next;
            do {
                Transport.Response response = get("/products", page);
                for (JsonNode node : array(response.body())) {
                    String id = text(node, "id");
                    if (id != null) ids.add(id);
                }
                next = response.nextPage();
                page = next == null ? -1 : Integer.parseInt(next);
            } while (next != null);
            productIds = List.copyOf(ids);
            return productIds;
        }
    }

    @Override
    public Optional<Item> read(Ref ref) {
        String path = singlePath(ref);
        if (path == null) return Optional.empty();
        try {
            Transport.Response response = get(path, 1);
            JsonNode node = response.body();
            if (node == null || node.isNull() || node.isArray()) return Optional.empty();
            return Optional.of(toItem(ref.entity(), node, parentProductByRef.get(key(ref))));
        } catch (Forbidden missing) {
            return Optional.empty();
        }
    }

    /**
     * Conservative inspect for the future restore preview: existing item (or absence)
     * plus link revisions when they can all be read. Natural-key ownership is NOT
     * proven here (that needs the spike + search semantics), so a recreate candidate
     * with a natural key gets a null guard and therefore CONFLICT, never a silent write.
     */
    @Override
    public Target inspect(Item desired) {
        Optional<Item> existing = read(desired.ref());
        Map<Ref, String> linkRevisions = new LinkedHashMap<>();
        for (List<Ref> refs : desired.links().values()) {
            for (Ref ref : refs) {
                Optional<Item> link = read(ref);
                if (link.isEmpty() || link.get().revision() == null || link.get().revision().isBlank()) {
                    return new Target(existing.orElse(null), null);
                }
                linkRevisions.put(ref, link.get().revision());
            }
        }
        if (existing.isEmpty() && hasNaturalKey(desired)) {
            return new Target(null, null);
        }
        return new Target(existing.orElse(null), new Guard(linkRevisions, Set.of()));
    }

    private static boolean hasNaturalKey(Item item) {
        return switch (item.ref().entity()) {
            case PRODUCT, CATEGORY, PAGE -> item.fields().keySet().stream()
                    .anyMatch(k -> k.equals("handle") || k.startsWith("handle."));
            case COUPON -> item.fields().containsKey("code");
            case VARIANT -> item.fields().containsKey("sku");
            default -> false;
        };
    }

    @Override
    public WriteResult write(Mutation mutation) {
        // Fail-closed in this milestone: capture/download only. Restore writes land in
        // RC-3.4.1 behind backup.restore.enabled + recorded best-effort acceptance.
        return new WriteResult(Outcome.REJECTED, null, null);
    }

    @Override
    public Reconciliation reconcile(Mutation mutation) {
        return new Reconciliation(Effect.UNKNOWN, null);
    }

    // ---- parsing: strict allowlist, anything else is dropped, never stored ----

    private Item toItem(Entity entity, JsonNode node, String parentProductId) {
        String id = text(node, "id");
        if (id == null) throw new IllegalStateException("backup item without id: " + entity);
        Ref ref = new Ref(entity, id);
        Map<String, String> fields = new TreeMap<>();
        Map<String, List<Ref>> links = new LinkedHashMap<>();
        Media media = null;
        switch (entity) {
            case CATEGORY -> {
                localized(node, "name", fields);
                localized(node, "description", fields);
                localized(node, "handle", fields);
                String parent = idOf(node.get("parent"));
                if (parent != null) links.put("parent", List.of(new Ref(Entity.CATEGORY, parent)));
            }
            case PRODUCT -> {
                localized(node, "name", fields);
                localized(node, "description", fields);
                localized(node, "handle", fields);
                putIfPresent(node, "published", fields);
                List<Ref> categories = new ArrayList<>();
                for (JsonNode category : array(node.get("categories"))) {
                    String categoryId = idOf(category);
                    if (categoryId != null) categories.add(new Ref(Entity.CATEGORY, categoryId));
                }
                if (!categories.isEmpty()) links.put("categories", categories);
            }
            case VARIANT -> {
                putIfPresent(node, "sku", fields);
                putIfPresent(node, "price", fields);
                putIfPresent(node, "stock", fields);
                String values = variantValues(node.get("values"));
                if (values != null) fields.put("values", values);
                String productId = parentProductId != null ? parentProductId : idOf(node.get("product_id"));
                if (productId != null) {
                    links.put("product", List.of(new Ref(Entity.PRODUCT, productId)));
                    parentProductByRef.put(key(ref), productId);
                }
                String imageId = idOf(node.get("image_id"));
                if (imageId != null) links.put("image", List.of(new Ref(Entity.PRODUCT_IMAGE, imageId)));
            }
            case PRODUCT_IMAGE -> {
                putIfPresent(node, "position", fields);
                localized(node, "alt", fields);
                String productId = parentProductId != null ? parentProductId : idOf(node.get("product_id"));
                if (productId != null) {
                    links.put("product", List.of(new Ref(Entity.PRODUCT, productId)));
                    parentProductByRef.put(key(ref), productId);
                }
                String src = text(node, "src");
                if (src != null && !src.isBlank()) {
                    media = downloadMedia(src);
                }
            }
            case PAGE -> {
                localized(node, "name", fields);
                localized(node, "content", fields);
                localized(node, "handle", fields);
            }
            case COUPON -> {
                for (String field : NuvemshopBackupContract.COUPON.modeledFields()) {
                    putIfPresent(node, field, fields);
                }
                List<Ref> categories = refs(node.get("categories"), Entity.CATEGORY);
                if (!categories.isEmpty()) links.put("categories", categories);
                List<Ref> products = refs(node.get("products"), Entity.PRODUCT);
                if (!products.isEmpty()) links.put("products", products);
            }
            default -> throw new IllegalStateException("No documented route for " + entity);
        }
        URI url = uriOrNull(text(node, "canonical_url"));
        if (url == null) url = uriOrNull(text(node, "url"));
        String updatedAt = text(node, "updated_at");
        String revision = (updatedAt == null ? "" : updatedAt) + "#" + sha256(canonical(fields, links));
        return new Item(ref, revision, url, fields, links, media);
    }

    private Media downloadMedia(String src) {
        URI url = URI.create(src.strip());
        requireSafeMediaUrl(url);
        beforeRequest.run();
        byte[] bytes = transport.getBytes(url, maxMediaBytes);
        if (bytes == null || bytes.length == 0) return null;
        if (bytes.length > maxMediaBytes) {
            throw new IllegalStateException("backup media exceeds size limit");
        }
        String path = url.getPath() == null ? "" : url.getPath();
        String filename = path.substring(path.lastIndexOf('/') + 1);
        if (filename.isBlank()) filename = "media";
        return new Media(filename, Base64.getEncoder().encodeToString(bytes));
    }

    /**
     * Anti-SSRF guard for media downloads: https only, no credentials, no localhost or
     * private/link-local literal IPs. DNS-rebinding to a private address through a
     * public name remains a residual risk to close with an egress allowlist at rollout.
     */
    static void requireSafeMediaUrl(URI url) {
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null
                || url.getUserInfo() != null) {
            throw new IllegalStateException("unsafe backup media url");
        }
        String host = url.getHost().toLowerCase(java.util.Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
            throw new IllegalStateException("unsafe backup media host");
        }
        try {
            InetAddress address = InetAddress.getByName(host);
            if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isAnyLocalAddress()) {
                // Only literal IPs resolve without DNS ambiguity here; a public CDN name
                // resolving privately is rejected too, which is the safe direction.
                throw new IllegalStateException("unsafe backup media host");
            }
        } catch (UnknownHostException unknown) {
            throw new IllegalStateException("backup media host does not resolve", unknown);
        }
    }

    private Transport.Response get(String path, int page) {
        beforeRequest.run();
        return transport.get(path, page, pageSize);
    }

    private static String collectionPath(Entity entity) {
        return switch (entity) {
            case CATEGORY -> "/categories";
            case PRODUCT -> "/products";
            case PAGE -> "/pages";
            case COUPON -> "/coupons";
            default -> throw new IllegalStateException("No collection route for " + entity);
        };
    }

    private String singlePath(Ref ref) {
        return switch (ref.entity()) {
            case CATEGORY -> "/categories/" + ref.id();
            case PRODUCT -> "/products/" + ref.id();
            case PAGE -> "/pages/" + ref.id();
            case COUPON -> "/coupons/" + ref.id();
            case VARIANT, PRODUCT_IMAGE -> {
                String productId = parentProductByRef.get(key(ref));
                if (productId == null) yield null;
                yield "/products/" + productId
                        + (ref.entity() == Entity.VARIANT ? "/variants/" : "/images/") + ref.id();
            }
            default -> null;
        };
    }

    private static String key(Ref ref) {
        return ref.entity() + ":" + ref.id();
    }

    private static List<JsonNode> array(JsonNode node) {
        List<JsonNode> rows = new ArrayList<>();
        if (node != null && node.isArray()) node.forEach(rows::add);
        return rows;
    }

    private static String text(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return null;
        String text = value.isValueNode() ? value.asText() : null;
        return text == null || text.isBlank() ? null : text.strip();
    }

    private static String idOf(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isValueNode()) {
            String text = node.asText();
            return text == null || text.isBlank() || "0".equals(text) ? null : text.strip();
        }
        return text(node, "id");
    }

    private static void putIfPresent(JsonNode node, String field, Map<String, String> fields) {
        String value = text(node, field);
        if (value != null) fields.put(field, value);
    }

    /** Localized value: {"pt":"...","es":"..."} flattens to field.pt/field.es; plain stays field. */
    private static void localized(JsonNode node, String field, Map<String, String> fields) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) return;
        if (value.isObject()) {
            for (String locale : LOCALES) {
                String text = text(value, locale);
                if (text != null) fields.put(field + "." + locale, text);
            }
        } else if (value.isValueNode()) {
            String text = value.asText();
            if (text != null && !text.isBlank()) fields.put(field, text.strip());
        }
    }

    private static String variantValues(JsonNode values) {
        if (values == null || values.isNull()) return null;
        List<String> parts = new ArrayList<>();
        for (JsonNode value : array(values)) {
            if (value.isObject()) {
                for (String locale : LOCALES) {
                    String text = text(value, locale);
                    if (text != null) {
                        parts.add(text);
                        break;
                    }
                }
            } else if (value.isValueNode() && !value.asText().isBlank()) {
                parts.add(value.asText().strip());
            }
        }
        return parts.isEmpty() ? null : String.join(" / ", parts);
    }

    private static List<Ref> refs(JsonNode node, Entity entity) {
        List<Ref> refs = new ArrayList<>();
        for (JsonNode entry : array(node)) {
            String id = idOf(entry);
            if (id != null) refs.add(new Ref(entity, id));
        }
        return refs;
    }

    private static URI uriOrNull(String value) {
        if (value == null) return null;
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null ? uri : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static String canonical(Map<String, String> fields, Map<String, List<Ref>> links) {
        StringBuilder out = new StringBuilder();
        new TreeMap<>(fields).forEach((k, v) -> out.append(k).append('=').append(v).append('\n'));
        new TreeMap<>(links).forEach((k, v) -> {
            out.append(k).append('=');
            v.forEach(ref -> out.append(ref.entity()).append(':').append(ref.id()).append(','));
            out.append('\n');
        });
        return out.toString();
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
