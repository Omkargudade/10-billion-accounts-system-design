package com.omkar.accounts.controller;

import com.omkar.accounts.util.TokenBucketRateLimiter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimiterTest {

    @Test
    void enforcesBurstLimit() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1.0, 2.0);
        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire());
    }
}
