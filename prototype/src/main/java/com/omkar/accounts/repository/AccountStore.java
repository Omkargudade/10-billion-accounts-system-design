package com.omkar.accounts.repository;

import java.time.Instant;

/**
 * Storage contract separating business logic from the underlying database implementation.
 * Production/emulator runtime uses {@link SpannerAccountRepository}.
 */
public interface AccountStore {

    /**
     * Strongly consistent point read for a canonical key (e.g. "u:alice" or "e:alice@example.com").
     *
     * @return true if the key is currently registered, false if absent at read time.
     */
    boolean isIdentifierTaken(String canonicalKey);

    /**
     * Atomically checks the idempotency receipt and, if absent, inserts:
     * Accounts + username IdentifierRegistry + email IdentifierRegistry + RegistrationRequests receipt.
     *
     * @param candidateAccountId 16-byte random UUID generated ONCE outside transaction retries.
     */
    CommitResult registerAtomically(
            byte[] candidateAccountId,
            String canonicalUsernameKey,
            String canonicalEmailKey,
            String signupSessionId,
            String idempotencyKey,
            byte[] payloadFingerprint,
            Instant receiptExpiresAt
    );
}
