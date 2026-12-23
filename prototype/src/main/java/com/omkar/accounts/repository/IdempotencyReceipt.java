package com.omkar.accounts.repository;

import java.time.Instant;

public record IdempotencyReceipt(
        byte[] payloadFingerprint,
        byte[] accountId,
        Instant expiresAt
) {
}
