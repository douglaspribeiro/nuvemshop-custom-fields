package br.com.nuvemcustomfields.cashback;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fixed-window in-memory rate limit for the public checkout API. Keys are hashes (store, buyer
 * email hash, remote address); raw emails/IPs are not retained. Single-instance assumption:
 * with multiple replicas the effective limit is per replica, which the pilot caps still bound.
 */
final class CashbackCheckoutRateLimiter {
    private record Window(long minute, int count) {}

    private final Clock clock;
    private final int perMinute;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    CashbackCheckoutRateLimiter(Clock clock, int perMinute) {
        this.clock = clock;
        this.perMinute = perMinute;
    }

    boolean tryAcquire(String key) {
        long minute = clock.instant().getEpochSecond() / 60;
        if (windows.size() > 10_000) {
            windows.entrySet().removeIf(entry -> entry.getValue().minute() < minute);
        }
        var window = windows.compute(key, (ignored, current) -> current == null || current.minute() != minute
                ? new Window(minute, 1)
                : new Window(minute, current.count() + 1));
        return window.count() <= perMinute;
    }
}
