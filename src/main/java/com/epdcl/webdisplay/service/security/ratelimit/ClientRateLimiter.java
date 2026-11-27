package com.epdcl.webdisplay.service.security.ratelimit;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Per-client rate limiting built on Resilience4j's RateLimiter.
 *
 * Resilience4j limits ONE resource ("N calls per period"). To limit each
 * client separately (each user / IP address), this class keeps one
 * Resilience4j RateLimiter per (rule, client) and removes idle ones, so an
 * attacker rotating through many IP addresses cannot exhaust memory.
 *
 * Note: state is per application instance. With several instances behind a
 * load balancer, use a shared store (e.g. Redis) instead.
 */
public class ClientRateLimiter {

    /** A limit: at most {@code limit} requests per {@code period}. */
    public record Rule(String name, int limit, Duration period) {
        public Rule {
            if (limit < 1 || period == null || period.isZero() || period.isNegative()) {
                throw new IllegalArgumentException("Invalid rate limit rule " + name);
            }
        }

        RateLimiterConfig toConfig() {
            return RateLimiterConfig.custom()
                    .limitForPeriod(limit)
                    .limitRefreshPeriod(period)
                    .timeoutDuration(Duration.ZERO) // never make a request wait: answer at once
                    .build();
        }

        /** "10/1m" style text, e.g. for logs. */
        public String describe() {
            return limit + " per " + (period.toSeconds() % 60 == 0 ? period.toMinutes() + " min" : period.toSeconds() + " s");
        }
    }

    /** Outcome of one request. {@code retryAfterSeconds} is 0 when allowed. */
    public record Decision(boolean allowed, int remaining, long retryAfterSeconds) { }

    private static final class Entry {
        final RateLimiter limiter;
        volatile long lastSeenNanos;

        Entry(RateLimiter limiter, long now) {
            this.limiter = limiter;
            this.lastSeenNanos = now;
        }
    }

    private final Map<String, Entry> limiters = new ConcurrentHashMap<>();
    private final Map<String, RateLimiterConfig> configs = new ConcurrentHashMap<>();
    private final int maxClients;

    public ClientRateLimiter() {
        this(100_000);
    }

    public ClientRateLimiter(int maxClients) {
        this.maxClients = maxClients;
    }

    public Decision tryAcquire(Rule rule, String clientKey) {
        long now = System.nanoTime();
        String key = rule.name() + "|" + clientKey;
        if (limiters.size() >= maxClients && !limiters.containsKey(key)) {
            evict(now);
        }
        RateLimiterConfig config = configs.computeIfAbsent(rule.name() + "|" + rule.limit() + "|" + rule.period(),
                k -> rule.toConfig());
        Entry entry = limiters.computeIfAbsent(key, k -> new Entry(RateLimiter.of(k, config), now));
        entry.lastSeenNanos = now;

        RateLimiter limiter = entry.limiter;
        if (limiter.acquirePermission()) {
            return new Decision(true, Math.max(0, limiter.getMetrics().getAvailablePermissions()), 0);
        }
        // The default Resilience4j implementation can tell how long until the next permit.
        long nanos = limiter instanceof AtomicRateLimiter atomic
                ? atomic.getDetailedMetrics().getNanosToWait()
                : rule.period().toNanos();
        long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(nanos + 999_999_999L));
        return new Decision(false, 0, seconds);
    }

    /** Number of tracked clients (for tests and monitoring). */
    public int size() {
        return limiters.size();
    }

    private void evict(long now) {
        // 1) Clients idle for 10 minutes: every rule's period has passed, nothing to remember.
        long idle = TimeUnit.MINUTES.toNanos(10);
        limiters.entrySet().removeIf(e -> now - e.getValue().lastSeenNanos > idle);
        if (limiters.size() < maxClients) {
            return;
        }
        // 2) Still full (many addresses at once): drop the least recently seen half.
        long[] seen = limiters.values().stream().mapToLong(e -> e.lastSeenNanos).sorted().toArray();
        if (seen.length == 0) {
            return;
        }
        long cutoff = seen[seen.length / 2];
        limiters.entrySet().removeIf(e -> e.getValue().lastSeenNanos <= cutoff);
    }
}
