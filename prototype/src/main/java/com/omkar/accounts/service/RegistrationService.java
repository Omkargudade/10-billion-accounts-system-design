package com.omkar.accounts.service;

import com.omkar.accounts.config.AppProperties;
import com.omkar.accounts.dto.RegisterResponse;
import com.omkar.accounts.repository.AccountStore;
import com.omkar.accounts.repository.CommitResult;
import com.omkar.accounts.util.IdentifierNormalizer;
import com.omkar.accounts.util.PayloadHasher;
import com.omkar.accounts.util.UuidBytesUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Coordinates atomic, idempotent account registration.
 *
 * Correctness guarantees:
 * - Normalizes username and email consistently before hashing/storage.
 * - Generates the candidate random 16-byte account ID ONCE outside transaction retries.
 * - Delegates all four inserts + idempotency check to a single atomic database transaction.
 */
@Service
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final AccountStore accountStore;
    private final SignupSessionService signupSessionService;
    private final long idempotencyTtlHours;

    public RegistrationService(
            AccountStore accountStore,
            SignupSessionService signupSessionService,
            AppProperties properties
    ) {
        this.accountStore = accountStore;
        this.signupSessionService = signupSessionService;
        this.idempotencyTtlHours = properties.getSpanner().getIdempotencyTtlHours();
    }

    public RegisterResponse register(
            String rawUsername,
            String rawEmail,
            String rawIdempotencyKey,
            String authorizationHeader
    ) {
        String idempotencyKey = IdentifierNormalizer.normalizeIdempotencyKey(rawIdempotencyKey);
        String normalizedUsername = IdentifierNormalizer.normalizeUsername(rawUsername);
        String normalizedEmail = IdentifierNormalizer.normalizeEmail(rawEmail);

        // Verify caller holds a valid, unexpired signup session bound to this canonical email.
        VerifiedSignupSession session = signupSessionService.verifyAuthorizationForEmail(
                authorizationHeader, normalizedEmail);

        String canonicalUsernameKey = IdentifierNormalizer.toCanonicalUsernameKey(normalizedUsername);
        String canonicalEmailKey = IdentifierNormalizer.toCanonicalEmailKey(normalizedEmail);
        byte[] payloadFingerprint = PayloadHasher.fingerprintRegistration(canonicalUsernameKey, canonicalEmailKey);

        // Generated ONCE outside the Spanner retry callback so retries stay deterministic.
        byte[] candidateAccountId = UuidBytesUtil.newRandomUuidBytes();
        Instant expiresAt = Instant.now().plus(idempotencyTtlHours, ChronoUnit.HOURS);

        CommitResult result = accountStore.registerAtomically(
                candidateAccountId,
                canonicalUsernameKey,
                canonicalEmailKey,
                session.sessionId(),
                idempotencyKey,
                payloadFingerprint,
                expiresAt
        );

        String accountIdStr = UuidBytesUtil.toUuidString(result.accountId());
        log.info("Registration completed outcome={} accountId={}",
                result.replayed() ? "REPLAYED" : "CREATED", accountIdStr);

        return new RegisterResponse("REGISTERED", accountIdStr, result.replayed());
    }
}
