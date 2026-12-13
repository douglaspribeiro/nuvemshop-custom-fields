package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Property;
import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Upload;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.springframework.web.client.RestClientException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProductionItemService {
    @org.springframework.beans.factory.annotation.Autowired
    private GlobalReleaseFlags releaseFlags;

    public enum State { PENDING, IN_PRODUCTION, READY, COMPLETED }
    public enum Priority { NORMAL, HIGH, URGENT }
    public enum Review { NONE, CHANGED, REMOVED, CANCELLED }
    public enum Operation { IMPORTED, PLATFORM_CHANGE, UPDATED, REVIEWED, COMPOSITION_LINKED }

    public record Key(long orderId, long itemId) {}
    public record Snapshot(String orderNumber, long productId, long variantId, String name,
                           List<String> variant, int quantity, String imageUrl,
                           List<Property> fields, List<String> fileIds, List<ProductionMediaService.Choice> images, String composition) {
        private Snapshot withComposition(String artifact) {
            return new Snapshot(orderNumber, productId, variantId, name, variant, quantity, imageUrl, fields, fileIds, images, artifact);
        }
    }
    public record Work(State state, Priority priority, LocalDate dueDate, String notes) {}
    public record Item(Key key, Instant createdAt, Snapshot snapshot, Snapshot current,
                       Review review, Work work, long revision) {
        public Snapshot productionSnapshot() {
            return review == Review.NONE && current != null ? current : snapshot;
        }
    }
    public record History(long revision, Instant changedAt, String actor, Operation operation, Work before, Work after, Review review) {}
    public record Filter(String order, String product, String variant, State state) {
        public Filter {
            order = filterText(order, 80);
            product = filterText(product, 160);
            variant = filterText(variant, 160);
        }

        private static String filterText(String value, int maxLength) {
            String text = Objects.toString(value, "").strip();
            if (text.length() > maxLength) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.filter.invalid");
            }
            return text;
        }

        boolean matches(Item item) {
            Snapshot snapshot = item.productionSnapshot();
            return includes(order, snapshot.orderNumber(), Long.toString(item.key().orderId()))
                    && includes(product, snapshot.name(), Long.toString(snapshot.productId()))
                    && includes(variant, String.join(" ", snapshot.variant()), Long.toString(snapshot.variantId()))
                    && (state == null || state == item.work().state());
        }

        private static boolean includes(String filter, String... fields) {
            if (filter == null || filter.isBlank()) return true;
            String query = filter.strip().toLowerCase(Locale.ROOT);
            for (String field : fields) if (field.toLowerCase(Locale.ROOT).contains(query)) return true;
            return false;
        }
    }

    private record Source(Key key, Snapshot snapshot, String signature) {}
    private record Stored(Item item, Instant updatedAt, String signature) {}
    private static final String COLUMNS = """
            order_id,item_id,order_created_at,source_updated_at,source_signature,snapshot,current_snapshot,
            review,state,priority,due_date,notes,revision
            """;
    private static final int MAX_RESULTS = 2000;
    private static final int MAX_BULK = 100;
    private static final Work DEFAULT_WORK = new Work(State.PENDING, Priority.NORMAL, null, "");

    private final Semaphore refreshSlots = new Semaphore(4);
    private final Set<Long> refreshing = ConcurrentHashMap.newKeySet();
    private final NuvemshopApiClient api;
    private final ProductionAccessService access;
    private final ProductionMediaService media;
    private final JdbcTemplate jdbc;
    private final StoreRepository stores;
    private final TransactionTemplate transactions;
    private final ReportService reports;
    private final BuyerUploadOrders attachments;
    private final LivePreviewPurchases compositions;
    private final ObjectMapper json;

    public ProductionItemService(JdbcTemplate jdbc, StoreRepository stores, TransactionTemplate transactions,
                                 ReportService reports, ObjectMapper json, NuvemshopApiClient api, ProductionAccessService access,
                                 ProductionMediaService media, BuyerUploadOrders attachments, LivePreviewPurchases compositions) {
        this.jdbc = jdbc;
        this.stores = stores;
        this.transactions = transactions;
        this.reports = reports;
        this.json = json;
        this.api = api;
        this.access = access;
        this.media = media;
        this.attachments = attachments;
        this.compositions = compositions;
    }

    public void synchronize(long storeId, JsonNode order) {
        stores.findActiveByStoreId(storeId).ifPresent(store -> synchronize(store, order));
    }

    public void refresh(Store store, OrderProductionService.Window window) {
        OrderProductionService.requireUltra(store);
        if (!OrderProductionService.hasOrderScope(store)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.unavailable");
        }
        long storeId = store.getStoreId();
        if (!refreshing.add(storeId)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
        if (!refreshSlots.tryAcquire()) {
            refreshing.remove(storeId);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
        }
        try {
            var seen = new java.util.HashSet<Long>();
            for (int page = 1; page <= 21; page++) {
                var orders = api.listOrdersForSales(store, page, 100, window.start().minusSeconds(1), window.end(), null, null);
                if (orders == null || !orders.isArray()) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "admin.dashboard.orders.load_failed");
                }
                if (orders.isEmpty()) return;
                if (page == 21) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.limit");
                for (JsonNode order : orders) {
                    Instant created = timestamp(order.path("created_at"));
                    if (created != null && !created.isBefore(window.start()) && created.isBefore(window.end())
                            && seen.add(order.path("id").asLong())) synchronize(store, order, true);
                }
                if (orders.size() < 100) return;
            }
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.load_failed");
        } finally {
            refreshSlots.release();
            refreshing.remove(storeId);
        }
    }

    public void synchronize(Store store, JsonNode order) {
        synchronize(store, order, false);
    }

    private void synchronize(Store store, JsonNode order, boolean reprocessing) {
        if (order == null || !OrderProductionService.allowed(store)) return;
        boolean createItems = releaseFlags.enabled(GlobalReleaseFlags.Flag.ULTRA_PRODUCTION);
        long orderId = order.path("id").asLong();
        Instant createdAt = timestamp(order.path("created_at"));
        if (orderId <= 0 || createdAt == null || !order.path("products").isArray()) return;
        Instant updatedAt = Objects.requireNonNullElse(timestamp(order.path("updated_at")), createdAt);
        boolean cancelled = "cancelled".equalsIgnoreCase(order.path("status").asText())
                || order.path("cancelled_at").isTextual();
        transactions.executeWithoutResult(tx -> {
            lock(store);
            var existing = jdbc.query("select " + COLUMNS + " from production_items where store_id=? and order_id=?",
                    (rs, row) -> stored(rs), store.getStoreId(), orderId);
            if (existing.stream().anyMatch(item -> item.updatedAt().isAfter(updatedAt))) return;

            if (reprocessing) attachments.reprocess(store.getStoreId(), order);
            compositions.reconcile(store.getStoreId(), orderId, order, createdAt);
            Map<Long, Source> lines = sources(store, order, orderId, createdAt, createItems,
                    existing.stream().map(record -> record.item().key().itemId()).collect(java.util.stream.Collectors.toSet()));
            boolean complete = lines.size() == order.path("products").size();
            for (Stored record : existing) {
                Item item = record.item();
                Source source = lines.remove(item.key().itemId());
                if (source == null && !complete && !cancelled) continue;
                synchronizeExisting(store.getStoreId(), record, source, cancelled, updatedAt);
            }
            // A previously confirmed composition may be attached after the flag is turned off.
            for (Source source : lines.values()) {
                if (source.snapshot() != null && (createItems || source.snapshot().composition() != null)) {
                    insert(store.getStoreId(), source, createdAt, updatedAt, cancelled);
                }
            }
        });
    }

    private Map<Long, Source> sources(Store store, JsonNode order, long orderId, Instant createdAt,
                                      boolean createItems, Set<Long> existing) {
        var recognized = new HashMap<Integer, br.com.nuvemcustomfields.dto.PersonalizedOrderSummary.Item>();
        var orders = reports.personalizedOrders(store, json.createArrayNode().add(order), false);
        orders.forEach(summary -> summary.items().forEach(item -> recognized.put(item.position(), item)));
        Map<Long, Source> lines = new LinkedHashMap<>();
        var products = order.path("products");
        for (int index = 0; index < products.size(); index++) {
            JsonNode line = products.get(index);
            long itemId = line.path("id").asLong();
            if (itemId <= 0) continue;
            var key = new Key(orderId, itemId);
            var composition = media.composition(store.getStoreId(), key, line);
            Snapshot snapshot = null;
            if (createItems || existing.contains(itemId) || composition != null) {
                var parsed = recognized.get(index + 1);
                var images = media.choices(store.getStoreId(), line, createdAt);
                if (parsed != null || !images.isEmpty() || composition != null) {
                    snapshot = new Snapshot(order.path("number").asText(Long.toString(orderId)), line.path("product_id").asLong(),
                            line.path("variant_id").asLong(), line.path("name").asText(""), values(line.path("variant_values")),
                            line.path("quantity").asInt(), parsed == null ? null : parsed.imageUrl(),
                            parsed == null ? List.of() : parsed.fieldGroups().stream()
                                    .map(field -> new Property(field.label(), field.value(), List.of())).toList(),
                            parsed == null ? List.of() : parsed.uploadIds(), images, composition);
                }
            }
            var source = new Source(key, snapshot, signature(line));
            if (lines.putIfAbsent(itemId, source) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "production.item.source.invalid");
            }
        }
        return lines;
    }

    private void insert(long storeId, Source source, Instant createdAt, Instant updatedAt, boolean cancelled) {
        Review review = cancelled ? Review.CANCELLED : Review.NONE;
        String snapshot = encode(source.snapshot());
        jdbc.update("""
                insert into production_items
                    (store_id,order_id,item_id,order_created_at,source_updated_at,source_signature,snapshot,
                    current_snapshot,review,state,priority,due_date,notes,revision)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,0)
                """, storeId, source.key().orderId(), source.key().itemId(), Timestamp.from(createdAt),
                Timestamp.from(updatedAt), source.signature(), snapshot, snapshot, review.name(),
                DEFAULT_WORK.state().name(), DEFAULT_WORK.priority().name(), null, DEFAULT_WORK.notes());
        history(storeId, source.key(), 0, "Nuvemshop", Operation.IMPORTED, Map.of("review", review));
    }

    private void synchronizeExisting(long storeId, Stored stored, Source source, boolean cancelled, Instant updatedAt) {
        Item item = stored.item();
        String signature = source == null ? "" : source.signature();
        boolean contentChanged = !signature.equals(stored.signature());
        Review review = cancelled ? Review.CANCELLED : source == null ? Review.REMOVED
                : contentChanged || item.review() == Review.CANCELLED ? Review.CHANGED : item.review();
        boolean changed = contentChanged || review != item.review();
        if (!changed) {
            if (source != null && source.snapshot() != null && source.snapshot().composition() != null
                    && (item.current() == null || item.current().composition() == null)) {
                Snapshot current = item.current() == null
                        ? source.snapshot() : item.current().withComposition(source.snapshot().composition());
                long revision = item.revision() + 1;
                jdbc.update("""
                        update production_items set source_updated_at=?,current_snapshot=?,revision=?
                        where store_id=? and order_id=? and item_id=?
                        """, Timestamp.from(updatedAt), encode(current), revision,
                        storeId, item.key().orderId(), item.key().itemId());
                history(storeId, item.key(), revision, "Nuvemshop", Operation.COMPOSITION_LINKED, Map.of());
            } else if (updatedAt.isAfter(stored.updatedAt())) {
                jdbc.update("update production_items set source_updated_at=? where store_id=? and order_id=? and item_id=?",
                        Timestamp.from(updatedAt), storeId, item.key().orderId(), item.key().itemId());
            }
            return;
        }
        Snapshot current = source == null ? null : source.snapshot();
        long revision = item.revision() + 1;
        jdbc.update("""
                update production_items set source_updated_at=?,source_signature=?,current_snapshot=?,review=?,revision=?
                where store_id=? and order_id=? and item_id=?
                """, Timestamp.from(updatedAt), signature, current == null ? null : encode(current),
                review.name(), revision, storeId, item.key().orderId(), item.key().itemId());
        history(storeId, item.key(), revision, "Nuvemshop", Operation.PLATFORM_CHANGE, Map.of("review", review));
    }

    public List<Item> list(Store store, OrderProductionService.Window window, Filter filter) {
        OrderProductionService.requireUltra(store);
        var result = jdbc.query("select " + COLUMNS + """
                  from production_items where store_id=? and order_created_at>=? and order_created_at<?
                  order by order_created_at desc,order_id desc,item_id limit ?
                """, (rs, row) -> stored(rs).item(), store.getStoreId(), Timestamp.from(window.start()),
                Timestamp.from(window.end()), MAX_RESULTS + 1);
        if (result.size() > MAX_RESULTS) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.limit");
        return result.stream().filter(filter::matches)
                .sorted(Comparator.comparing((Item item) -> item.work().priority()).reversed()
                        .thenComparing(item -> item.work().dueDate(), Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    public Item get(Store store, Key key) {
        OrderProductionService.requireUltra(store);
        return requireItem(store.getStoreId(), key);
    }

    public List<Upload> files(Store store, Item item) {
        OrderProductionService.requireUltra(store);
        var attachments = jdbc.query("""
                select id,original_name from buyer_uploads
                where store_id=? and order_id=? and order_item_id=? and state='ORDERED'
                and expires_at>current_timestamp(6) order by created_at,id
                """, (rs, row) -> new Upload(rs.getString(1), rs.getString(2)), store.getStoreId(),
                item.key().orderId(), item.key().itemId());
        var composition = jdbc.queryForList("""
                select id from live_preview_purchases where store_id=? and order_id=? and item_id=?
                and expires_at>current_timestamp(6)
                """, String.class, store.getStoreId(), item.key().orderId(), item.key().itemId());
        if (composition.isEmpty()) return attachments;
        var files = new ArrayList<>(attachments);
        files.add(new Upload(composition.getFirst(), "composicao.json"));
        return List.copyOf(files);
    }

    public String compositionFile(Store store, Item item, String id) {
        OrderProductionService.requireUltra(store);
        return compositions.snapshot(store.getStoreId(), item.key().orderId(), item.key().itemId(), id);
    }

    public Map<Key, Integer> fileCounts(Store store, OrderProductionService.Window window) {
        OrderProductionService.requireUltra(store);
        Map<Key, Integer> counts = new HashMap<>();
        jdbc.query("""
                select p.order_id,p.item_id,count(u.id)+count(distinct c.id)
                from production_items p
                left join buyer_uploads u on u.store_id=p.store_id and u.order_id=p.order_id and u.order_item_id=p.item_id
                    and u.state='ORDERED' and u.expires_at>current_timestamp(6)
                left join live_preview_purchases c on c.store_id=p.store_id and c.order_id=p.order_id and c.item_id=p.item_id
                    and c.expires_at>current_timestamp(6)
                where p.store_id=? and p.order_created_at>=? and p.order_created_at<?
                    and (u.id is not null or c.id is not null)
                group by p.order_id,p.item_id
                """, rs -> {
            counts.put(new Key(rs.getLong(1), rs.getLong(2)), rs.getInt(3));
        }, store.getStoreId(), Timestamp.from(window.start()), Timestamp.from(window.end()));
        return counts;
    }

    public List<History> history(Store store, Key key) {
        get(store, key);
        return jdbc.query("""
                select h.revision,h.changed_at,coalesce(m.name,h.actor),h.operation,h.details
                from production_item_history h left join production_members m on m.store_id=h.store_id and m.id=h.actor
                where h.store_id=? and h.order_id=? and h.item_id=? order by h.revision desc
                """, (rs, row) -> readHistory(rs), store.getStoreId(), key.orderId(), key.itemId());
    }

    public void update(Store store, Map<Key, Long> selected, State state, Priority priority, LocalDate dueDate,
                       String notes, boolean replaceDetails, boolean acknowledgeReview, String actor) {
        if (selected.isEmpty() || selected.size() > MAX_BULK || state == null || actor == null || actor.isBlank()
                || (replaceDetails && (priority == null || notes == null || notes.length() > 2000))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.item.invalid");
        }
        transactions.executeWithoutResult(tx -> {
            lock(store);
            if (!Objects.equals(store.getStoreId(), access.require(actor).store().getStoreId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "production.access.denied");
            }
            for (var entry : selected.entrySet()) {
                Item item = requireItem(store.getStoreId(), entry.getKey());
                if (item.revision() != entry.getValue()
                        || (item.review() != Review.NONE && !(acknowledgeReview && item.review() == Review.CHANGED
                        && item.current() != null))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "production.item.conflict");
                }
                Work before = item.work();
                Work after = replaceDetails ? new Work(state, priority, dueDate, notes)
                        : new Work(state, before.priority(), before.dueDate(), before.notes());
                if (before.equals(after) && item.review() == Review.NONE) continue;

                long revision = item.revision() + 1;
                jdbc.update("""
                        update production_items set state=?,priority=?,due_date=?,notes=?,revision=?,review=?
                        where store_id=? and order_id=? and item_id=?
                        """, after.state().name(), after.priority().name(), after.dueDate(), after.notes(), revision,
                        Review.NONE.name(), store.getStoreId(), item.key().orderId(), item.key().itemId());
                history(store.getStoreId(), item.key(), revision, actor,
                        item.review() == Review.NONE ? Operation.UPDATED : Operation.REVIEWED,
                        Map.of("before", before, "after", after));
            }
        });
    }

    private Item requireItem(long storeId, Key key) {
        return jdbc.query("select " + COLUMNS + " from production_items where store_id=? and order_id=? and item_id=?",
                        (rs, row) -> stored(rs).item(), storeId, key.orderId(), key.itemId())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void lock(Store store) {
        Store active = stores.findActiveByStoreIdForUpdate(store.getStoreId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        OrderProductionService.requireUltra(active);
    }

    private void history(long storeId, Key key, long revision, String actor, Operation operation, Object details) {
        jdbc.update("""
                insert into production_item_history (store_id,order_id,item_id,revision,changed_at,actor,operation,details)
                values (?,?,?,?,?,?,?,?)
                """, storeId, key.orderId(), key.itemId(), revision, Timestamp.from(Instant.now()), actor,
                operation.name(), encode(details));
    }

    private Stored stored(ResultSet rs) throws SQLException {
        var key = new Key(rs.getLong("order_id"), rs.getLong("item_id"));
        var work = new Work(State.valueOf(rs.getString("state")), Priority.valueOf(rs.getString("priority")),
                rs.getObject("due_date", LocalDate.class), rs.getString("notes"));
        var item = new Item(key, rs.getTimestamp("order_created_at").toInstant(), decode(rs.getString("snapshot")),
                decode(rs.getString("current_snapshot")), Review.valueOf(rs.getString("review")), work, rs.getLong("revision"));
        return new Stored(item, rs.getTimestamp("source_updated_at").toInstant(), rs.getString("source_signature"));
    }

    private History readHistory(ResultSet rs) throws SQLException {
        try {
            JsonNode details = json.readTree(rs.getString(5));
            Work before = details.has("before") ? json.treeToValue(details.path("before"), Work.class) : null;
            Work after = details.has("after") ? json.treeToValue(details.path("after"), Work.class) : null;
            Review review = details.has("review") ? Review.valueOf(details.path("review").asText()) : Review.NONE;
            return new History(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                    Operation.valueOf(rs.getString(4)), before, after, review);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Snapshot decode(String raw) {
        try {
            return raw == null ? null : json.readValue(raw, Snapshot.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String signature(JsonNode line) {
        var properties = new TreeMap<String, List<String>>();
        JsonNode node = line.path("properties");
        if (node.isObject()) node.fields().forEachRemaining(entry -> collect(properties, entry.getKey(), entry.getValue()));
        if (node.isArray()) {
            for (var field : node) collect(properties, field.path("name").asText(field.path("key").asText()), field.path("value"));
        }
        var content = List.of(line.path("product_id").asLong(), line.path("variant_id").asLong(),
                line.path("quantity").asInt(), values(line.path("variant_values")), properties);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(encode(content).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void collect(Map<String, List<String>> properties, String key, JsonNode value) {
        properties.computeIfAbsent(key, ignored -> new ArrayList<>()).addAll(value.isArray() ? values(value) : List.of(value.asText()));
    }

    private static List<String> values(JsonNode array) {
        List<String> values = new ArrayList<>();
        if (array.isArray()) for (JsonNode node : array) if (node.isValueNode() && !node.isNull()) values.add(node.asText());
        return List.copyOf(values);
    }

    static Instant timestamp(JsonNode value) {
        try {
            return OffsetDateTime.parse(value.asText().replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2")).toInstant();
        } catch (DateTimeParseException ex) {
            return null;
        }
    }
}
