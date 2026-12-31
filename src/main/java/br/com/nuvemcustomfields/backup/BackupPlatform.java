package br.com.nuvemcustomfields.backup;

import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Port bound by an adapter to one authenticated installation, including its generation. */
public interface BackupPlatform {
    enum Entity { CATEGORY, CATEGORY_IMAGE, PRODUCT, VARIANT, PRODUCT_IMAGE, PAGE, COUPON, NATIVE_FIELD }
    enum Action { READ, UPDATE, RECREATE }

    record Installation(String platform, String app, String store, String generation, String market) { }
    record Ref(Entity entity, String id) { }

    record Media(String filename, String base64) {
        public Media {
            if (Base64.getDecoder().decode(base64).length == 0) {
                throw new IllegalArgumentException("Empty backup media");
            }
        }

        public byte[] bytes() {
            return Base64.getDecoder().decode(base64);
        }
    }

    record Item(Ref ref, String revision, URI url, Map<String, String> fields,
                Map<String, List<Ref>> links, Media media) {
        public Item {
            fields = Map.copyOf(fields);
            links = links.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                    Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
        }
    }

    /**
     * How a write is protected against a concurrent edit.
     * GUARDED: the platform atomically compares the expected revision/absence (CAS).
     * BEST_EFFORT: no CAS exists (Nuvemshop API); the adapter re-inspects immediately
     * before writing and verifies by re-reading afterwards, but the window between
     * re-inspection and write cannot be closed. Only usable with a recorded
     * {@link BestEffortAcceptance} from the merchant (decision of 2026-12-31).
     * NONE: writing is not offered.
     */
    enum WriteMode { GUARDED, BEST_EFFORT, NONE }

    /** Recorded, explicit merchant acceptance of the best-effort concurrency window. */
    record BestEffortAcceptance(Installation installation, String acceptedBy,
                                java.time.Instant acceptedAt, String termsVersion) {
        public BestEffortAcceptance {
            if (installation == null || acceptedBy == null || acceptedBy.isBlank()
                    || acceptedAt == null || termsVersion == null || termsVersion.isBlank()) {
                throw new IllegalArgumentException("Incomplete best-effort acceptance");
            }
        }
    }

    /** Field and relationship coverage must include every value in the proposed write. */
    record Capability(boolean supported, WriteMode writeMode, Set<String> fields,
                      Set<String> links, boolean media) {
        public Capability {
            writeMode = writeMode == null ? WriteMode.NONE : writeMode;
            fields = Set.copyOf(fields);
            links = Set.copyOf(links);
        }

        /** Compatibility constructor: {@code true} meant an atomic guarded write. */
        public Capability(boolean supported, boolean guardedWrite, Set<String> fields,
                          Set<String> links, boolean media) {
            this(supported, guardedWrite ? WriteMode.GUARDED : WriteMode.NONE, fields, links, media);
        }

        public boolean guardedWrite() {
            return writeMode == WriteMode.GUARDED;
        }

        boolean covers(Item item) {
            return fields.containsAll(item.fields().keySet()) && links.containsAll(item.links().keySet())
                    && (item.media() == null || media);
        }
    }

    record Page(List<Item> items, String nextCursor) {
        public Page {
            items = List.copyOf(items);
        }
    }

    record Guard(Map<Ref, String> linkRevisions, Set<Ref> keyConflicts) {
        public Guard {
            linkRevisions = Map.copyOf(linkRevisions);
            keyConflicts = Set.copyOf(keyConflicts);
        }
    }

    record Target(Item existing, Guard guard) { }

    record OperationId(Installation installation, String snapshot, String request) { }
    record Mutation(OperationId operation, Action action, Item desired, Target expected) { }
    enum Outcome { APPLIED, REJECTED, THROTTLED, UNCERTAIN }
    record WriteResult(Outcome outcome, Ref appliedRef, Duration retryAfter) { }
    enum Effect { APPLIED, NO_EFFECT, UNKNOWN }
    record Reconciliation(Effect effect, Ref appliedRef) { }

    Installation installation();
    boolean active();
    Capability capability(Entity entity, Action action);
    Page readPage(Entity entity, String cursor);

    /**
     * Resolve by identity within the authenticated installation. Report conflicting owners of the
     * proposed natural keys and the revisions of every resolved link. Use a null guard if identity,
     * key ownership or the linked state cannot be established.
     */
    Target inspect(Item desired);

    /**
     * GUARDED adapters atomically compare the target revision or absence, relevant link
     * revisions and natural-key ownership before writing. BEST_EFFORT adapters re-inspect
     * immediately before writing and return REJECTED when the observed target no longer
     * matches {@code mutation.expected()}; a concurrent edit landing after that
     * re-inspection cannot be detected before the write and must surface in verification.
     */
    WriteResult write(Mutation mutation);

    /** Establish the exact effect of an exception, a lost response or an ambiguous upstream status. */
    Reconciliation reconcile(Mutation mutation);

    Optional<Item> read(Ref ref);
}
