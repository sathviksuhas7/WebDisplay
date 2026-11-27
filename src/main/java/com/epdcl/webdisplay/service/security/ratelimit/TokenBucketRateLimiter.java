package com.epdcl.webdisplay.service.security.ratelimit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Token-bucket rate limiter (in memory, thread safe).
 *
 * Each (rule, client) pair has a bucket holding up to {@code capacity} tokens.
 * A request takes one token; tokens refill continuously at
 * {@code refillPerMinute}. This allows short bursts (a user clicking quickly)
 * while capping the sustained rate (a script hammering an endpoint).
 *
 * Memory is bounded: buckets idle long enough to be full again carry no
 * information and are swept away; if the map is still too large (e.g. an
 * attacker rotating through many IP addresses) the oldest buckets are dropped.
 *
 * Note: state is per application instance. For several instances behind a load
 * balancer, the same interface can be backed by Redis.
 */
public class TokenBucketRateLimiter {

    /** A limit: {@code capacity} requests in a burst, refilled at {@code refillPerMinute}. */
    public record Rule(String name, int capacity, double refillPerMinute) {
        public Rule {
            if (capacity < 1 || refillPerMinute <= 0) {
                throw new IllegalArgumentException("Invalid rate limit rule " + name);
            }
        }
    }

    /** Outcome of one request. {@code retryAfterSeconds} is 0 when allowed. */
    public record Decision(boolean allowed, int remaining, long retryAfterSeconds) { }

    private static final class Bucket {
        double tokens;
        long lastRefillNanos;
        long lastSeenNanos;

        Bucket(double tokens, long now) {
            this.tokens = tokens;
            this.lastRefillNanos = now;
            this.lastSeenNanos = now;
        }
    }

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final LongSupplier nanoClock;
    private final int maxBuckets;

    public TokenBucketRateLimiter() {
        this(System::nanoTime, 100_000);
    }

    public TokenBucketRateLimiter(LongSupplier nanoClock, int maxBuckets) {
        this.nanoClock = nanoClock;
        this.maxBuckets = maxBuckets;
    }

    public Decision tryConsume(Rule rule, String clientKey) {
        long now = nanoClock.getAsLong();
        String key = rule.name() + "|" + clientKey;

        if (buckets.size() >= maxBuckets && !buckets.containsKey(key)) {
            evict(now);
        }

        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(rule.capacity(), now));
        synchronized (bucket) {
            double perNano = rule.refillPerMinute() / 60_000_000_000d;
            long elapsed = Math.max(0, now - bucket.lastRefillNanos);
            bucket.tokens = Math.min(rule.capacity(), bucket.tokens + elapsed * perNano);
            bucket.lastRefillNanos = now;
            bucket.lastSeenNanos = now;

            if (bucket.tokens >= 1d) {
                bucket.tokens -= 1d;
                return new Decision(true, (int) Math.floor(bucket.tokens), 0);
            }
            double missing = 1d - bucket.tokens;
            long waitSeconds = (long) Math.ceil(missing / perNano / 1_000_000_000d);
            return new Decision(false, 0, Math.max(1, waitSeconds));
        }
    }

    /** Number of tracked buckets (for tests and monitoring). */
    public int size() {
        return buckets.size();
    }

    private void evict(long now) {
        // 1) Drop buckets not used for 10 minutes: every rule refills within that time.
        long idle = 10L * 60 * 1_000_000_000L;
        buckets.entrySet().removeIf(e -> now - e.getValue().lastSeenNanos > idle);
        if (buckets.size() < maxBuckets) {
            return;
        }
        // 2) Still full: drop the least recently used half.
        long[] seen = buckets.values().stream().mapToLong(b -> b.lastSeenNanos).sorted().toArray();
        if (seen.length == 0) {
            return;
        }
        long cutoff = seen[seen.length / 2];
        buckets.entrySet().removeIf(e -> e.getValue().lastSeenNanos <= cutoff);
    }
}
