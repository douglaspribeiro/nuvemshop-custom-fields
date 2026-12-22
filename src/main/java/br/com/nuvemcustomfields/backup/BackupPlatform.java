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

    /** Field and relationship coverage must include every value in the proposed write. */
    record Capability(boolean supported, boolean guardedWrite, Set<String> fields,
                      Set<String> links, boolean media) {
        public Capability {
            fields = Set.copyOf(fields);
            links = Set.copyOf(links);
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
     * Atomically compare the target revision or absence, relevant link revisions and natural-key
     * ownership before writing. Return REJECTED if any condition fails. A preceding inspect call
     * does not satisfy this guarantee.
     */
    WriteResult write(Mutation mutation);

    /** Establish the exact effect of an exception, a lost response or an ambiguous upstream status. */
    Reconciliation reconcile(Mutation mutation);

    Optional<Item> read(Ref ref);
}
