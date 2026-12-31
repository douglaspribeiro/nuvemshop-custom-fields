package br.com.nuvemcustomfields.backup;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-store token bucket for backup API calls. Capture is background work: it must never
 * starve the merchant-facing app or trip the platform limit for the whole installation.
 * A 429 from the platform is handled by the caller (pause that store, keep the cursor);
 * this limiter only paces our own requests.
 */
public final class BackupRateLimiter {

    private final double permitsPerSecond;
    private final LongSupplier nanoTime;
    private final Map<Long, Bucket> buckets = new ConcurrentHashMap<>();

    private static final class Bucket {
        double tokens;
        long lastNanos;

        Bucket(double tokens, long lastNanos) {
            this.tokens = tokens;
            this.lastNanos = lastNanos;
        }
    }

    public BackupRateLimiter(double permitsPerSecond) {
        this(permitsPerSecond, System::nanoTime);
    }

    BackupRateLimiter(double permitsPerSecond, LongSupplier nanoTime) {
        if (permitsPerSecond <= 0) throw new IllegalArgumentException("permitsPerSecond must be positive");
        this.permitsPerSecond = permitsPerSecond;
        this.nanoTime = nanoTime;
    }

    /** Blocks until a permit is available for this store. */
    public void acquire(long storeId) {
        Duration wait;
        synchronized (bucket(storeId)) {
            wait = reserve(storeId);
        }
        if (!wait.isZero() && !wait.isNegative()) {
            try {
                Thread.sleep(wait.toMillis() + 1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("backup rate limiter interrupted", interrupted);
            }
        }
    }

    /** Reserves one permit and returns how long the caller should wait before using it. */
    Duration reserve(long storeId) {
        Bucket bucket = bucket(storeId);
        synchronized (bucket) {
            long now = nanoTime.getAsLong();
            double refill = (now - bucket.lastNanos) / 1_000_000_000.0 * permitsPerSecond;
            bucket.tokens = Math.min(permitsPerSecond, bucket.tokens + refill);
            bucket.lastNanos = now;
            bucket.tokens -= 1.0;
            if (bucket.tokens >= 0) return Duration.ZERO;
            return Duration.ofMillis((long) Math.ceil(-bucket.tokens / permitsPerSecond * 1000.0));
        }
    }

    private Bucket bucket(long storeId) {
        return buckets.computeIfAbsent(storeId, id -> new Bucket(permitsPerSecond, nanoTime.getAsLong()));
    }
}
