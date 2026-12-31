package br.com.nuvemcustomfields.conversion;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Fixed-window limiter for the public telemetry writes, per visitor IP + store and per store
 * as a whole, so a single source cannot inflate a store's results or the events table.
 * The IP comes from {@code getRemoteAddr()} like the other public rate filters.
 */
@Component
class ConversionTelemetryLimiter {
    private final ConversionAccess access;
    private final Cache<String, AtomicInteger> windows = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(100_000).build();

    ConversionTelemetryLimiter(ConversionAccess access) {
        this.access = access;
    }

    boolean tryAcquire(long storeId, String remoteAddress) {
        var telemetry = access.properties().telemetry();
        String ip = remoteAddress == null || remoteAddress.isBlank() ? "unknown" : remoteAddress;
        return increment("ip:" + storeId + ":" + ip) <= telemetry.perIpLimit()
                && increment("store:" + storeId) <= telemetry.perStoreLimit();
    }

    private int increment(String key) {
        return windows.get(key, ignored -> new AtomicInteger()).incrementAndGet();
    }
}
