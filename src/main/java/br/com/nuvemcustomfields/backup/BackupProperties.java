package br.com.nuvemcustomfields.backup;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Set;

/**
 * BAL-01 configuration. Everything is fail-closed by default: capture and restore have
 * independent flags (both off), no store is allowlisted, no bucket is configured and no
 * credential is bundled. Turning capture on without a bucket/provider/allowlist still
 * captures nothing.
 */
@ConfigurationProperties(prefix = "backup")
public record BackupProperties(
        Capture capture,
        Restore restore,
        Storage storage,
        Export export) {

    public record Capture(boolean enabled, Set<Long> allowlistStoreIds, Duration pollInterval,
                          int maxConcurrentStores, double requestsPerSecondPerStore,
                          Duration lease, Duration retryBackoff, int pageSize) {
        public Capture {
            allowlistStoreIds = allowlistStoreIds == null ? Set.of() : Set.copyOf(allowlistStoreIds);
            pollInterval = pollInterval == null ? Duration.ofMinutes(5) : pollInterval;
            maxConcurrentStores = maxConcurrentStores <= 0 ? 2 : maxConcurrentStores;
            requestsPerSecondPerStore = requestsPerSecondPerStore <= 0 ? 2.0 : requestsPerSecondPerStore;
            lease = lease == null ? Duration.ofMinutes(30) : lease;
            retryBackoff = retryBackoff == null ? Duration.ofMinutes(15) : retryBackoff;
            pageSize = pageSize <= 0 ? 200 : Math.min(pageSize, 200);
        }

        public boolean allows(long storeId) {
            return enabled && allowlistStoreIds.contains(storeId);
        }
    }

    /** Restore stays off in this milestone even if capture is on; see marco report. */
    public record Restore(boolean enabled, Set<Long> allowlistStoreIds, String termsVersion) {
        public Restore {
            allowlistStoreIds = allowlistStoreIds == null ? Set.of() : Set.copyOf(allowlistStoreIds);
            termsVersion = termsVersion == null || termsVersion.isBlank() ? "bal01-best-effort-v1" : termsVersion;
        }

        public boolean allows(long storeId) {
            return enabled && allowlistStoreIds.contains(storeId);
        }
    }

    public enum StorageProvider { NONE, MEMORY, S3, OCI }

    /**
     * Dedicated bucket/prefix for snapshots. MEMORY exists only for tests/local drills
     * and loses data on restart; it must never be a production setting.
     */
    public record Storage(StorageProvider provider, String bucket, String prefix,
                          String region, String namespace, String auth, String configFile,
                          String profile, long maxMediaBytes) {
        public Storage {
            provider = provider == null ? StorageProvider.NONE : provider;
            bucket = bucket == null ? "" : bucket.strip();
            prefix = prefix == null || prefix.isBlank() ? "backup" : prefix.replaceAll("^/+|/+$", "");
            region = region == null || region.isBlank() ? "sa-saopaulo-1" : region.strip();
            namespace = namespace == null ? "" : namespace.strip();
            auth = auth == null || auth.isBlank() ? "CONFIG_FILE" : auth.strip();
            configFile = configFile == null || configFile.isBlank() ? "~/.oci/config" : configFile.strip();
            profile = profile == null || profile.isBlank() ? "DEFAULT" : profile.strip();
            maxMediaBytes = maxMediaBytes <= 0 ? 20L * 1024 * 1024 : maxMediaBytes;
        }

        public boolean configured() {
            return switch (provider) {
                case NONE -> false;
                case MEMORY -> true;
                case S3 -> !bucket.isBlank();
                case OCI -> !bucket.isBlank() && !namespace.isBlank();
            };
        }
    }

    /** signingKey HMACs the export manifest; without it export refuses (fail-closed). */
    public record Export(String signingKey, long maxBytes, int pbkdf2Iterations) {
        public Export {
            signingKey = signingKey == null ? "" : signingKey;
            maxBytes = maxBytes <= 0 ? 512L * 1024 * 1024 : maxBytes;
            pbkdf2Iterations = pbkdf2Iterations <= 0 ? 600_000 : pbkdf2Iterations;
        }

        public boolean configured() {
            return signingKey.length() >= 32;
        }
    }

    public BackupProperties {
        capture = capture == null ? new Capture(false, Set.of(), null, 0, 0, null, null, 0) : capture;
        restore = restore == null ? new Restore(false, Set.of(), null) : restore;
        storage = storage == null
                ? new Storage(StorageProvider.NONE, "", null, null, "", null, null, null, 0) : storage;
        export = export == null ? new Export("", 0, 0) : export;
    }
}
