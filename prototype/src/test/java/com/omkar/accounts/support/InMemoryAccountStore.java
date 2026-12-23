package com.omkar.accounts.support;

import com.omkar.accounts.exception.IdempotencyKeyMismatchException;
import com.omkar.accounts.exception.IdentifierConflictException;
import com.omkar.accounts.repository.AccountStore;
import com.omkar.accounts.repository.CommitResult;
import com.omkar.accounts.repository.IdempotencyReceipt;
import com.omkar.accounts.util.UuidBytesUtil;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * TEST-ONLY in-memory double implementing {@link AccountStore} with atomic rollback semantics.
 *
 * IMPORTANT:
 * This class is used ONLY for fast local unit/service tests when Docker / Google Spanner Emulator
 * is unavailable. It does NOT represent distributed Spanner behavior, replication, TrueTime, or
 * 10-billion-account scale. Always run {@code SpannerEmulatorIntegrationTest} against the real
 * Google Spanner Emulator container for database-level verification.
 */
public class InMemoryAccountStore implements AccountStore {

    private record ReceiptKey(String sessionId, String requestKey) {
    }

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private final Map<String, byte[]> accounts = new HashMap<>();
    private final Map<String, byte[]> identifierRegistry = new HashMap<>();
    private final Map<ReceiptKey, IdempotencyReceipt> registrationRequests = new HashMap<>();

    @Override
    public boolean isIdentifierTaken(String canonicalKey) {
        lock.readLock().lock();
        try {
            return identifierRegistry.containsKey(canonicalKey);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public CommitResult registerAtomically(
            byte[] candidateAccountId,
            String canonicalUsernameKey,
            String canonicalEmailKey,
            String signupSessionId,
            String idempotencyKey,
            byte[] payloadFingerprint,
            Instant receiptExpiresAt
    ) {
        lock.writeLock().lock();
        try {
            ReceiptKey receiptKey = new ReceiptKey(signupSessionId, idempotencyKey);
            IdempotencyReceipt existing = registrationRequests.get(receiptKey);
            if (existing != null) {
                if (!Arrays.equals(existing.payloadFingerprint(), payloadFingerprint)) {
                    throw new IdempotencyKeyMismatchException(
                            "Idempotency-Key was already used with a different registration payload in this signup session.");
                }
                return CommitResult.replayed(existing.accountId().clone());
            }

            // Simulate atomic INSERT checks: fail BEFORE mutating any map so rollback is exact.
            String accountIdStr = UuidBytesUtil.toUuidString(candidateAccountId);
            if (accounts.containsKey(accountIdStr)
                    || identifierRegistry.containsKey(canonicalUsernameKey)
                    || identifierRegistry.containsKey(canonicalEmailKey)) {
                throw new IdentifierConflictException("The requested username or email is already unavailable.");
            }

            byte[] idCopy = candidateAccountId.clone();
            accounts.put(accountIdStr, idCopy);
            identifierRegistry.put(canonicalUsernameKey, idCopy);
            identifierRegistry.put(canonicalEmailKey, idCopy);
            registrationRequests.put(receiptKey, new IdempotencyReceipt(
                    payloadFingerprint.clone(), idCopy, receiptExpiresAt));

            return CommitResult.created(idCopy.clone());
        } finally {
            lock.writeLock().unlock();
        }
    }

    public int countAccounts() {
        lock.readLock().lock();
        try {
            return accounts.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public int countIdentifiers() {
        lock.readLock().lock();
        try {
            return identifierRegistry.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public int countReceipts() {
        lock.readLock().lock();
        try {
            return registrationRequests.size();
        } finally {
            lock.readLock().unlock();
        }
    }
}
