package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.PersonalizedOrderSummary;
import br.com.nuvemcustomfields.entity.OrderProductionStatus.State;
import br.com.nuvemcustomfields.entity.PlanType;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.repository.StoreRepository;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderProductionService {

    public static final int DEFAULT_WINDOW_DAYS = 30;
    public static final int MAX_WINDOW_DAYS = 90;
    public static final ZoneId PRODUCTION_ZONE = ZoneId.of("America/Sao_Paulo");

    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;
    private static final int MAX_FIELDS = 20_000;
    private static final long MAX_TEXT = 8_000_000;

    private final NuvemshopApiClient api;
    private final ReportService reports;
    private final JdbcTemplate jdbc;
    private final StoreRepository stores;
    private final TransactionTemplate tx;
    private final Semaphore imports = new Semaphore(4);
    private final Set<Long> inFlightStores = ConcurrentHashMap.newKeySet();

    public OrderProductionService(NuvemshopApiClient api, ReportService reports, JdbcTemplate jdbc,
                                  StoreRepository stores, TransactionTemplate tx) {
        this.api = api;
        this.reports = reports;
        this.jdbc = jdbc;
        this.stores = stores;
        this.tx = tx;
    }

    public record Window(LocalDate from, LocalDate to) {
        public static Window resolve(LocalDate from, LocalDate to, LocalDate today) {
            LocalDate end = to == null ? today : to;
            LocalDate start = from == null ? end.minusDays(DEFAULT_WINDOW_DAYS - 1L) : from;
            if (end.isAfter(today) || start.isAfter(end) || ChronoUnit.DAYS.between(start, end) >= MAX_WINDOW_DAYS) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.window.invalid");
            }
            return new Window(start, end);
        }

        public static Window resolve(LocalDate from, LocalDate to) {
            return resolve(from, to, LocalDate.now(PRODUCTION_ZONE));
        }

        public Instant start() {
            return from.atStartOfDay(PRODUCTION_ZONE).toInstant();
        }

        public Instant end() {
            return to.plusDays(1).atStartOfDay(PRODUCTION_ZONE).toInstant();
        }
    }

    public record Order(PersonalizedOrderSummary details, State status, Instant updatedAt) {}
    public record Updated(long orderId, State status, Instant updatedAt) {}
    private record Saved(State status, Instant updatedAt) {}

    public static boolean allowed(Store store) {
        return store != null && store.getEffectivePlan() == PlanType.PREMIUM_ULTRA;
    }

    public static void requireUltra(Store store) {
        if (!allowed(store)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "production.upgrade");
        }
    }

    public static Window parseWindow(String fromRaw, String toRaw) {
        return parseWindow(fromRaw, toRaw, LocalDate.now(PRODUCTION_ZONE));
    }

    public static Window parseWindow(String fromRaw, String toRaw, LocalDate today) {
        LocalDate from = parseDate(fromRaw);
        LocalDate to = parseDate(toRaw);
        return Window.resolve(from, to, today);
    }

    public static State parseStatus(String raw) {
        if (raw == null || raw.isBlank() || "ALL".equalsIgnoreCase(raw.strip())) {
            return null;
        }
        try {
            return State.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.status.invalid");
        }
    }

    public static State requireStatus(String raw) {
        State state = parseStatus(raw);
        if (state == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.status.invalid");
        }
        return state;
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.strip());
        } catch (DateTimeParseException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.window.invalid");
        }
    }

    public static boolean hasOrderScope(Store store) {
        return Arrays.stream(Objects.toString(store.getScope(), "").split(","))
                .map(String::strip)
                .anyMatch(Set.of("read_orders", "write_orders")::contains);
    }

    private static void requireOrderScope(Store store) {
        if (!hasOrderScope(store)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.unavailable");
        }
    }

    public List<Order> list(Store store, Window window, State filter) {
        requireUltra(store);
        requireOrderScope(store);
        if (!inFlightStores.add(store.getStoreId())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
        }
        if (!imports.tryAcquire()) {
            inFlightStores.remove(store.getStoreId());
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
        }
        try {
            return load(store, window, filter);
        } finally {
            imports.release();
            inFlightStores.remove(store.getStoreId());
        }
    }

    private List<Order> load(Store store, Window window, State filter) {
        Set<Long> seen = new HashSet<>();
        List<Order> result = new ArrayList<>();
        int fieldCount = 0;
        long textLength = 0;
        for (int page = 1; page <= MAX_PAGES + 1; page++) {
            com.fasterxml.jackson.databind.JsonNode batch;
            try {
                batch = api.listOrdersForSales(store, page, PAGE_SIZE, window.start().minusSeconds(1), window.end(), null, null);
            } catch (HttpClientErrorException.TooManyRequests ex) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
            } catch (RestClientException ex) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.load_failed");
            }
            if (batch == null || !batch.isArray()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.load_failed");
            }
            if (batch.isEmpty()) {
                break;
            }
            if (page > MAX_PAGES) {
                throw limit();
            }

            var selected = JsonNodeFactory.instance.arrayNode();
            for (var order : batch) {
                long id = order.path("id").asLong();
                if (id > 0 && seen.add(id) && inWindow(order.path("created_at").asText(""), window)) {
                    selected.add(order);
                }
            }
            List<PersonalizedOrderSummary> orders;
            try {
                orders = reports.personalizedOrders(store, selected, false);
            } catch (OrderPersonalizationCatalog.Unavailable ex) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.load_failed");
            }
            Map<Long, Saved> states = savedStates(store, orders);
            for (var order : orders) {
                Saved saved = states.getOrDefault(order.id(), new Saved(State.PENDING, null));
                if (filter != null && filter != saved.status()) {
                    continue;
                }
                for (var item : order.items()) {
                    fieldCount += 1 + item.fieldGroups().size();
                    textLength += item.name().length();
                    for (var field : item.fieldGroups()) {
                        textLength += field.label().length() + field.value().length();
                        for (var file : field.files()) {
                            textLength += file.name().length();
                        }
                    }
                }
                if (fieldCount > MAX_FIELDS || textLength > MAX_TEXT) {
                    throw limit();
                }
                result.add(new Order(order, saved.status(), saved.updatedAt()));
            }
            if (batch.size() < PAGE_SIZE) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private Map<Long, Saved> savedStates(Store store, List<PersonalizedOrderSummary> orders) {
        if (orders.isEmpty()) {
            return Map.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(store.getStoreId());
        orders.forEach(order -> args.add(order.id()));
        Map<Long, Saved> result = new HashMap<>();
        String markers = String.join(",", Collections.nCopies(orders.size(), "?"));
        jdbc.query("select order_id,status,updated_at from order_production_status where store_id=? and order_id in (" + markers + ")",
                rs -> {
                    result.put(rs.getLong(1), new Saved(State.valueOf(rs.getString(2)), rs.getTimestamp(3).toInstant()));
                },
                args.toArray());
        return result;
    }

    public Updated update(Store store, long orderId, State state) {
        requireUltra(store);
        requireOrderScope(store);
        if (state == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "production.status.invalid");
        }
        if (orderId <= 0) {
            throw missing();
        }
        com.fasterxml.jackson.databind.JsonNode order;
        try {
            order = api.getOrder(store, orderId);
        } catch (HttpClientErrorException.NotFound ex) {
            throw missing();
        } catch (HttpClientErrorException.TooManyRequests ex) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "production.busy");
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.load_failed");
        }
        try {
            if (order == null || order.path("id").asLong() != orderId
                    || reports.personalizedOrders(store, JsonNodeFactory.instance.arrayNode().add(order), false).isEmpty()) {
                throw missing();
            }
        } catch (OrderPersonalizationCatalog.Unavailable ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "admin.dashboard.orders.load_failed");
        }
        return tx.execute(transaction -> {
            Store locked = stores.findActiveByStoreIdForUpdate(store.getStoreId()).orElseThrow(OrderProductionService::missing);
            requireUltra(locked);
            var existing = jdbc.queryForList(
                    "select status, updated_at from order_production_status where store_id=? and order_id=?",
                    store.getStoreId(), orderId);
            if (!existing.isEmpty() && state.name().equals(existing.getFirst().get("status"))) {
                Instant existingAt = existing.getFirst().get("updated_at") instanceof Timestamp ts
                        ? ts.toInstant() : Instant.now();
                return new Updated(orderId, state, existingAt);
            }
            Instant now = Instant.now();
            jdbc.update("""
                    insert into order_production_status (store_id,order_id,status,updated_at) values (?,?,?,?)
                    on duplicate key update status=values(status),updated_at=values(updated_at)
                    """, store.getStoreId(), orderId, state.name(), Timestamp.from(now));
            String previous = existing.isEmpty() ? State.PENDING.name() : String.valueOf(existing.getFirst().get("status"));
            LoggerFactory.getLogger(OrderProductionService.class).info(
                    "production.status.changed store_id={} order_id={} previous={} status={}",
                    store.getStoreId(), orderId, previous, state);
            return new Updated(orderId, state, now);
        });
    }

    private static boolean inWindow(String raw, Window window) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            Instant created = OffsetDateTime.parse(raw.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2")).toInstant();
            return !created.isBefore(window.start()) && created.isBefore(window.end());
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "production.order.missing");
    }

    private static ResponseStatusException limit() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "production.limit");
    }
}
