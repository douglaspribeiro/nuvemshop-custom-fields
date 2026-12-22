package br.com.nuvemcustomfields.backup;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static br.com.nuvemcustomfields.backup.BackupPlatform.*;

public final class BackupCapture {
    public enum Coverage { COMPLETE, PARTIAL, UNSUPPORTED, FAILED }

    public record Entry(Item item, String mediaSha256) {
        public boolean intact() {
            return java.util.Objects.equals(mediaSha256, digest(item.media()));
        }
    }

    public record Manifest(Installation installation, String id, Instant startedAt,
                           Map<Ref, Entry> items, Map<Entity, Coverage> coverage) {
        public Manifest {
            items = Map.copyOf(items);
            coverage = Map.copyOf(coverage);
        }

        public boolean restorable() {
            return coverage.size() == Entity.values().length && !coverage.containsValue(Coverage.FAILED)
                    && items.values().stream().allMatch(Entry::intact);
        }

        public Map<Entity, Long> counts() {
            Map<Entity, Long> counts = new EnumMap<>(Entity.class);
            coverage.keySet().forEach(entity -> counts.put(entity, 0L));
            items.keySet().forEach(ref -> counts.merge(ref.entity(), 1L, Long::sum));
            return Map.copyOf(counts);
        }
    }

    /** Retains completed entity reads and resumes the same snapshot after a failure. */
    public static final class Capture {
        private final Installation installation;
        private final String id;
        private final Instant startedAt;
        private final Map<Ref, Entry> items = new LinkedHashMap<>();
        private final Map<Entity, Coverage> coverage = new EnumMap<>(Entity.class);
        private final Map<Entity, String> cursors = new EnumMap<>(Entity.class);
        private final Set<String> visitedCursors = new HashSet<>();

        Capture(Installation installation, String id, Instant startedAt) {
            this.installation = installation;
            this.id = id;
            this.startedAt = startedAt;
        }

        public synchronized Manifest resume(BackupPlatform platform) {
            requireAccess(installation, platform);
            for (Entity entity : Entity.values()) {
                Coverage status = coverage.get(entity);
                if (status != null && status != Coverage.FAILED) {
                    continue;
                }
                try {
                    capture(platform, entity);
                } catch (RuntimeException failure) {
                    coverage.put(entity, Coverage.FAILED);
                    break;
                }
            }
            requireAccess(installation, platform);
            return new Manifest(installation, id, startedAt, items, coverage);
        }

        private void capture(BackupPlatform platform, Entity entity) {
            Capability capability = platform.capability(entity, Action.READ);
            if (!capability.supported()) {
                if (cursors.containsKey(entity)) {
                    throw new IllegalStateException("Capture capability changed");
                }
                coverage.put(entity, Coverage.UNSUPPORTED);
                return;
            }

            String cursor = cursors.get(entity);
            do {
                requireAccess(installation, platform);
                Page page = platform.readPage(entity, cursor);
                String next = page.nextCursor();
                if (next != null && (next.equals(cursor) || visitedCursors.contains(next))) {
                    throw new IllegalStateException("Repeated page cursor");
                }
                Map<Ref, Entry> entries = new LinkedHashMap<>();
                for (Item item : page.items()) {
                    if (item.ref().entity() != entity || !capability.covers(item)) {
                        throw new IllegalStateException("Entity does not match capture capability");
                    }
                    Entry entry = new Entry(item, digest(item.media()));
                    if (items.containsKey(item.ref()) || entries.putIfAbsent(item.ref(), entry) != null) {
                        throw new IllegalStateException("Repeated item in capture");
                    }
                }
                items.putAll(entries);
                if (cursor != null) {
                    visitedCursors.add(cursor);
                }
                cursors.put(entity, next);
                cursor = next;
            } while (cursor != null);

            visitedCursors.clear();
            boolean missingMedia = List.of(Entity.PRODUCT_IMAGE, Entity.CATEGORY_IMAGE).contains(entity)
                    && (!capability.media() || items.values().stream().anyMatch(
                    entry -> entry.item().ref().entity() == entity && entry.item().media() == null));
            coverage.put(entity, missingMedia ? Coverage.PARTIAL : Coverage.COMPLETE);
        }
    }

    private record Event(Installation installation, String id) { }

    private final Map<Event, Capture> captures = new HashMap<>();

    public synchronized Capture start(BackupPlatform platform, String eventId, Clock clock) {
        requireAccess(platform.installation(), platform);
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("Missing backup event ID");
        }
        Event event = new Event(platform.installation(), eventId);
        return captures.computeIfAbsent(event, key -> new Capture(key.installation(), key.id(), clock.instant()));
    }

    static void requireAccess(Installation installation, BackupPlatform platform) {
        if (!installation.equals(platform.installation()) || !platform.active()) {
            throw new IllegalArgumentException("Backup installation unavailable");
        }
    }

    private static String digest(Media media) {
        if (media == null) {
            return null;
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(media.bytes()));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
