package br.com.nuvemcustomfields.backup;

import java.util.Optional;

/**
 * Dedicated snapshot object storage (own port; deliberately not BuyerFileStorage, whose
 * router/provider semantics belong to buyer uploads). Keys are content-addressed for
 * media ({@code backup/{storeId}/media/{sha256}}), so {@link #putIfAbsent} is the dedup
 * primitive: the same bytes for the same store are stored once. Dedup is per store,
 * never global, to keep erasure/isolation per merchant.
 */
public interface BackupObjectStorage {

    boolean configured();

    String describe();

    /** @return true when this call stored the object, false when it already existed. */
    boolean putIfAbsent(String key, byte[] bytes, String contentType);

    Optional<byte[]> get(String key);

    boolean exists(String key);

    void delete(String key);

    static String mediaKey(String prefix, long storeId, String sha256) {
        return prefix + "/" + storeId + "/media/" + sha256;
    }

    static String manifestKey(String prefix, long storeId, String snapshotId) {
        return prefix + "/" + storeId + "/snapshots/" + snapshotId + "/manifest.json.gz";
    }
}
