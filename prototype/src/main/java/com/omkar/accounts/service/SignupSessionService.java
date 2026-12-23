package com.omkar.accounts.service;

import com.omkar.accounts.config.AppProperties;
import com.omkar.accounts.exception.UnauthorizedSessionException;
import com.omkar.accounts.util.IdentifierNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

/**
 * TEST-ONLY local signup session verifier.
 *
 * In production, an external signup workflow proves mailbox ownership (e.g., email OTP/magic link)
 * and issues a signed, short-lived server token bound to that exact canonical email address.
 *
 * For local prototype demonstrations, this service issues and validates HMAC-SHA256 signed tokens
 * when {@code app.auth.dev-token-enabled=true}. If {@code APP_DEV_SESSION_SECRET} is unset, a
 * fresh random secret is generated in memory at startup so no hardcoded secret is committed.
 */
@Service
public class SignupSessionService {

    private static final Logger log = LoggerFactory.getLogger(SignupSessionService.class);
    private static final String TOKEN_VERSION = "dev1";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final boolean devTokenEnabled;
    private final long sessionTtlHours;
    private final byte[] hmacKey;

    public SignupSessionService(AppProperties properties) {
        AppProperties.Auth auth = properties.getAuth();
        this.devTokenEnabled = auth.isDevTokenEnabled();
        this.sessionTtlHours = auth.getSessionTtlHours();

        String configuredSecret = auth.getDevHmacSecret();
        if (configuredSecret != null && !configuredSecret.isBlank()) {
            this.hmacKey = configuredSecret.getBytes(StandardCharsets.UTF_8);
            log.info("SignupSessionService initialized with configured local dev signing secret.");
        } else {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.hmacKey = random;
            log.info("SignupSessionService initialized with ephemeral random local dev signing key (restart invalidates old tokens).");
        }
    }

    /**
     * TEST-ONLY helper to mint a signed signup session token bound to one canonical email address.
     */
    public String issueDevSessionToken(String normalizedEmail) {
        if (!devTokenEnabled) {
            throw new UnauthorizedSessionException("Local test-only session issuance is disabled.");
        }
        String sessionId = UUID.randomUUID().toString();
        long expiresEpochSec = Instant.now().plus(sessionTtlHours, ChronoUnit.HOURS).getEpochSecond();
        String encodedEmail = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(normalizedEmail.getBytes(StandardCharsets.UTF_8));
        String payload = TOKEN_VERSION + "." + sessionId + "." + expiresEpochSec + "." + encodedEmail;
        String signature = sign(payload);
        return payload + "." + signature;
    }

    /**
     * Extracts and verifies the Bearer token and ensures it is bound to the exact canonical email.
     */
    public VerifiedSignupSession verifyAuthorizationForEmail(String authorizationHeader, String expectedNormalizedEmail) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER_PREFIX)) {
            throw new UnauthorizedSessionException("Authorization header must use Bearer <verified-signup-session>.");
        }
        String token = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        VerifiedSignupSession session = parseAndVerify(token);

        byte[] actualBytes = session.canonicalEmail().getBytes(StandardCharsets.UTF_8);
        byte[] expectedBytes = expectedNormalizedEmail.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(actualBytes, expectedBytes)) {
            throw new UnauthorizedSessionException("Signup session token is not authorized for the requested email.");
        }
        return session;
    }

    public VerifiedSignupSession parseAndVerify(String token) {
        if (!devTokenEnabled) {
            throw new UnauthorizedSessionException("No production session verifier is configured in this local prototype.");
        }
        if (token == null || token.isBlank()) {
            throw new UnauthorizedSessionException("Signup session token is missing.");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 5 || !TOKEN_VERSION.equals(parts[0])) {
            throw new UnauthorizedSessionException("Malformed signup session token.");
        }

        String sessionId = parts[1];
        String expiresRaw = parts[2];
        String encodedEmail = parts[3];
        String providedSignature = parts[4];

        String payload = parts[0] + "." + sessionId + "." + expiresRaw + "." + encodedEmail;
        String expectedSignature = sign(payload);
        if (!MessageDigest.isEqual(
                providedSignature.getBytes(StandardCharsets.UTF_8),
                expectedSignature.getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthorizedSessionException("Invalid signup session token signature.");
        }

        long expiresEpochSec;
        try {
            expiresEpochSec = Long.parseLong(expiresRaw);
        } catch (NumberFormatException ex) {
            throw new UnauthorizedSessionException("Malformed signup session token expiry.");
        }

        Instant expiresAt = Instant.ofEpochSecond(expiresEpochSec);
        if (Instant.now().isAfter(expiresAt)) {
            throw new UnauthorizedSessionException("Signup session token has expired.");
        }

        String decodedEmail;
        try {
            decodedEmail = new String(Base64.getUrlDecoder().decode(encodedEmail), StandardCharsets.UTF_8);
            decodedEmail = IdentifierNormalizer.normalizeEmail(decodedEmail);
        } catch (RuntimeException ex) {
            throw new UnauthorizedSessionException("Malformed email claim inside signup session token.");
        }

        if (sessionId.isBlank() || sessionId.length() > 128) {
            throw new UnauthorizedSessionException("Invalid session ID in token.");
        }

        return new VerifiedSignupSession(sessionId, decodedEmail, expiresAt);
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(hmacKey, HMAC_ALGORITHM));
            byte[] rawSig = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(rawSig);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to sign local signup session token.", e);
        }
    }
}
