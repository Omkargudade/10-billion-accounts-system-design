package com.omkar.accounts.service;

import java.time.Instant;

/**
 * Represents a verified signup session bound to a single canonical email address.
 */
public record VerifiedSignupSession(
        String sessionId,
        String canonicalEmail,
        Instant expiresAt
) {
}
