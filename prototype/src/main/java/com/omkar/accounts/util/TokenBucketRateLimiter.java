package com.omkar.accounts.util;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Simple lock-free token bucket rate limiter for local prototype overload protection (HTTP 429).
 * For production, enforce distributed rate limits at the API gateway / edge layer.
 */
public class TokenBucketRateLimiter {

    private record BucketState(double tokens, long lastRefillNanos) {
    }

    private final double refillTokensPerNano;
    private final double capacity;
    private final AtomicReference<BucketState> state;

    public TokenBucketRateLimiter(double requestsPerSecond, double burstCapacity) {
        if (requestsPerSecond <= 0 || burstCapacity <= 0) {
            throw new IllegalArgumentException("Rate limiter parameters must be positive.");
        }
        this.refillTokensPerNano = requestsPerSecond / 1_000_000_000.0;
        this.capacity = burstCapacity;
        this.state = new AtomicReference<>(new BucketState(burstCapacity, System.nanoTime()));
    }

    public boolean tryAcquire() {
        long now = System.nanoTime();
        while (true) {
            BucketState current = state.get();
            long elapsed = Math.max(0L, now - current.lastRefillNanos());
            double refilled = Math.min(capacity, current.tokens() + elapsed * refillTokensPerNano);
            if (refilled < 1.0) {
                return false;
            }
            BucketState next = new BucketState(refilled - 1.0, now);
            if (state.compareAndSet(current, next)) {
                return true;
            }
        }
    }
}
