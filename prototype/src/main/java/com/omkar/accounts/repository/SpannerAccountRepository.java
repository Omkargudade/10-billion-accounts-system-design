package com.omkar.accounts.repository;

import com.google.cloud.ByteArray;
import com.google.cloud.Timestamp;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.ErrorCode;
import com.google.cloud.spanner.Options;
import com.google.cloud.spanner.ResultSet;
import com.google.cloud.spanner.SpannerException;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.TransactionContext;
import com.omkar.accounts.config.AppProperties;
import com.omkar.accounts.exception.IdempotencyKeyMismatchException;
import com.omkar.accounts.exception.IdentifierConflictException;
import com.omkar.accounts.exception.ServiceUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Authoritative Google Spanner implementation of {@link AccountStore}.
 *
 * Key design choices (see ../design-document.md Sections 5-7):
 * - Strong point read for availability checks using the exact (bucket, canonical_key) primary key.
 * - One serializable read-write transaction inserts Accounts + username row + email row + receipt.
 * - Uses SQL INSERT (never UPSERT / INSERT_OR_UPDATE) so uniqueness violations roll back the whole transaction.
 * - Reconciles ALREADY_EXISTS and ambiguous transport/timeout failures with a strong read of the
 *   scoped idempotency receipt before deciding between replay (200), conflict (409), or unknown (503).
 */
@Repository
public class SpannerAccountRepository implements AccountStore {

    private static final Logger log = LoggerFactory.getLogger(SpannerAccountRepository.class);

    private static final String STATUS_ACTIVE = "ACTIVE";

    private static final String SQL_CHECK_IDENTIFIER = """
            SELECT 1
            FROM IdentifierRegistry
            WHERE bucket = MOD(MOD(FARM_FINGERPRINT(@canonicalKey), 1024) + 1024, 1024)
              AND canonical_key = @canonicalKey
            LIMIT 1
            """;

    private static final String SQL_READ_RECEIPT = """
            SELECT payload_fingerprint, account_id, expires_at
            FROM RegistrationRequests
            WHERE signup_session_id = @sessionId
              AND request_key = @requestKey
            """;

    private static final String SQL_INSERT_ACCOUNT = """
            INSERT INTO Accounts (account_id, created_at, status)
            VALUES (@accountId, PENDING_COMMIT_TIMESTAMP(), @status)
            """;

    // `bucket` is omitted because Spanner computes it automatically as a STORED generated primary key column.
    private static final String SQL_INSERT_IDENTIFIER = """
            INSERT INTO IdentifierRegistry (canonical_key, account_id, created_at, status)
            VALUES (@canonicalKey, @accountId, PENDING_COMMIT_TIMESTAMP(), @status)
            """;

    private static final String SQL_INSERT_RECEIPT = """
            INSERT INTO RegistrationRequests (
                signup_session_id,
                request_key,
                payload_fingerprint,
                account_id,
                created_at,
                expires_at
            )
            VALUES (@sessionId, @requestKey, @fingerprint, @accountId, PENDING_COMMIT_TIMESTAMP(), @expiresAt)
            """;

    private final DatabaseClient databaseClient;
    private final long transactionTimeoutMs;

    public SpannerAccountRepository(DatabaseClient databaseClient, AppProperties properties) {
        this.databaseClient = databaseClient;
        this.transactionTimeoutMs = properties.getSpanner().getTransactionTimeoutMs();
    }

    @Override
    public boolean isIdentifierTaken(String canonicalKey) {
        Statement stmt = Statement.newBuilder(SQL_CHECK_IDENTIFIER)
                .bind("canonicalKey").to(canonicalKey)
                .build();

        try (ResultSet rs = databaseClient.singleUse().executeQuery(stmt, Options.tag("check_identifier"))) {
            return rs.next();
        } catch (SpannerException ex) {
            log.warn("Strong read failed with spannerErrorCode={}", ex.getErrorCode());
            throw new ServiceUnavailableException(
                    "Unable to verify identifier availability right now. Please retry.", ex);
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
        long deadlineNanos = System.nanoTime() + transactionTimeoutMs * 1_000_000L;
        int attempt = 0;

        while (true) {
            attempt++;
            try {
                return databaseClient.readWriteTransaction(Options.tag("register_account"))
                        .run(tx -> executeRegistrationTx(
                                tx,
                                candidateAccountId,
                                canonicalUsernameKey,
                                canonicalEmailKey,
                                signupSessionId,
                                idempotencyKey,
                                payloadFingerprint,
                                receiptExpiresAt
                        ));
            } catch (IdempotencyKeyMismatchException ex) {
                throw ex;
            } catch (SpannerException ex) {
                ErrorCode code = ex.getErrorCode();

                if (code == ErrorCode.ALREADY_EXISTS) {
                    // Transaction rolled back completely. Reconcile whether this was a duplicate
                    // idempotency receipt (concurrent replay) or a genuinely competing identifier.
                    return reconcileAfterConflict(signupSessionId, idempotencyKey, payloadFingerprint);
                }

                if (code == ErrorCode.ABORTED) {
                    // Note: The Spanner client retries ABORTED internally; if an ABORTED still surfaces
                    // (for example under high contention on the single-writer local emulator), retry
                    // with jitter up to the configured bounded deadline.
                    long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
                    if (remainingMs > 20L) {
                        sleepWithJitter(Math.min(remainingMs, Math.min(250L, 15L * attempt)));
                        continue;
                    }
                }

                // Ambiguous or unavailable outcome: strongly read the receipt before returning 503.
                log.warn("Registration transaction failed with spannerErrorCode={} attempt={}", code, attempt);
                return reconcileAfterAmbiguousOutcome(signupSessionId, idempotencyKey, payloadFingerprint, ex);
            }
        }
    }

    private CommitResult executeRegistrationTx(
            TransactionContext tx,
            byte[] candidateAccountId,
            String canonicalUsernameKey,
            String canonicalEmailKey,
            String signupSessionId,
            String idempotencyKey,
            byte[] payloadFingerprint,
            Instant receiptExpiresAt
    ) {
        // 1. Check scoped idempotency receipt first inside the same serializable transaction.
        Optional<IdempotencyReceipt> existing = readReceipt(tx::executeQuery, signupSessionId, idempotencyKey);
        if (existing.isPresent()) {
            return evaluateExistingReceipt(existing.get(), payloadFingerprint);
        }

        ByteArray accountIdBytes = ByteArray.copyFrom(candidateAccountId);
        ByteArray fingerprintBytes = ByteArray.copyFrom(payloadFingerprint);
        Timestamp expiresAtTs = Timestamp.ofTimeSecondsAndNanos(
                receiptExpiresAt.getEpochSecond(),
                receiptExpiresAt.getNano()
        );

        // 2. INSERT minimal account row.
        tx.executeUpdate(Statement.newBuilder(SQL_INSERT_ACCOUNT)
                .bind("accountId").to(accountIdBytes)
                .bind("status").to(STATUS_ACTIVE)
                .build());

        // 3. INSERT canonical username claim (fails whole tx if already owned).
        tx.executeUpdate(Statement.newBuilder(SQL_INSERT_IDENTIFIER)
                .bind("canonicalKey").to(canonicalUsernameKey)
                .bind("accountId").to(accountIdBytes)
                .bind("status").to(STATUS_ACTIVE)
                .build());

        // 4. INSERT canonical email claim (fails whole tx if already owned).
        tx.executeUpdate(Statement.newBuilder(SQL_INSERT_IDENTIFIER)
                .bind("canonicalKey").to(canonicalEmailKey)
                .bind("accountId").to(accountIdBytes)
                .bind("status").to(STATUS_ACTIVE)
                .build());

        // 5. INSERT scoped idempotency receipt.
        tx.executeUpdate(Statement.newBuilder(SQL_INSERT_RECEIPT)
                .bind("sessionId").to(signupSessionId)
                .bind("requestKey").to(idempotencyKey)
                .bind("fingerprint").to(fingerprintBytes)
                .bind("accountId").to(accountIdBytes)
                .bind("expiresAt").to(expiresAtTs)
                .build());

        return CommitResult.created(candidateAccountId);
    }

    private CommitResult reconcileAfterConflict(
            String signupSessionId,
            String idempotencyKey,
            byte[] payloadFingerprint
    ) {
        try {
            Optional<IdempotencyReceipt> receipt = readReceiptStrong(signupSessionId, idempotencyKey);
            if (receipt.isPresent()) {
                return evaluateExistingReceipt(receipt.get(), payloadFingerprint);
            }
        } catch (SpannerException ex) {
            log.warn("Failed to reconcile receipt after ALREADY_EXISTS code={}", ex.getErrorCode());
            throw new ServiceUnavailableException(
                    "Registration outcome is temporarily unresolved. Retry with the same Idempotency-Key.", ex);
        }
        throw new IdentifierConflictException("The requested username or email is already unavailable.");
    }

    private CommitResult reconcileAfterAmbiguousOutcome(
            String signupSessionId,
            String idempotencyKey,
            byte[] payloadFingerprint,
            SpannerException original
    ) {
        try {
            Optional<IdempotencyReceipt> receipt = readReceiptStrong(signupSessionId, idempotencyKey);
            if (receipt.isPresent()) {
                return evaluateExistingReceipt(receipt.get(), payloadFingerprint);
            }
        } catch (SpannerException readEx) {
            log.warn("Could not strongly read receipt during reconciliation code={}", readEx.getErrorCode());
        }
        throw new ServiceUnavailableException(
                "Registration outcome is unresolved or database is temporarily unavailable. Retry with the same Idempotency-Key.",
                original
        );
    }

    private CommitResult evaluateExistingReceipt(IdempotencyReceipt receipt, byte[] expectedFingerprint) {
        if (!Arrays.equals(receipt.payloadFingerprint(), expectedFingerprint)) {
            throw new IdempotencyKeyMismatchException(
                    "Idempotency-Key was already used with a different registration payload in this signup session.");
        }
        return CommitResult.replayed(receipt.accountId());
    }

    private Optional<IdempotencyReceipt> readReceiptStrong(String signupSessionId, String idempotencyKey) {
        return readReceipt(databaseClient.singleUse()::executeQuery, signupSessionId, idempotencyKey);
    }

    private Optional<IdempotencyReceipt> readReceipt(
            QueryExecutor executor,
            String signupSessionId,
            String idempotencyKey
    ) {
        Statement stmt = Statement.newBuilder(SQL_READ_RECEIPT)
                .bind("sessionId").to(signupSessionId)
                .bind("requestKey").to(idempotencyKey)
                .build();

        try (ResultSet rs = executor.execute(stmt)) {
            if (!rs.next()) {
                return Optional.empty();
            }
            byte[] fingerprint = rs.getBytes("payload_fingerprint").toByteArray();
            byte[] accountId = rs.getBytes("account_id").toByteArray();
            Timestamp expiresTs = rs.getTimestamp("expires_at");
            Instant expiresAt = Instant.ofEpochSecond(expiresTs.getSeconds(), expiresTs.getNanos());
            return Optional.of(new IdempotencyReceipt(fingerprint, accountId, expiresAt));
        }
    }

    private void sleepWithJitter(long maxDelayMs) {
        long delayMs = ThreadLocalRandom.current().nextLong(5L, Math.max(6L, maxDelayMs + 1L));
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceUnavailableException("Interrupted while retrying registration transaction.", e);
        }
    }

    @FunctionalInterface
    private interface QueryExecutor {
        ResultSet execute(Statement statement);
    }
}
