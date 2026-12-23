package com.omkar.accounts.controller;

import com.omkar.accounts.dto.EmailAvailabilityRequest;
import com.omkar.accounts.dto.ErrorResponse;
import com.omkar.accounts.service.SignupSessionService;
import com.omkar.accounts.service.VerifiedSignupSession;
import com.omkar.accounts.util.IdentifierNormalizer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.Map;

/**
 * TEST-ONLY local helper controller to simulate a verified signup session (email ownership proof)
 * for local demos and automated tests. Active ONLY when {@code app.auth.dev-token-enabled=true}
 * (disabled by default; enabled explicitly in the {@code local-demo} profile).
 *
 * Also enforces server-side loopback caller checks and rejects proxied requests
 * carrying {@code X-Forwarded-For} or {@code Forwarded} headers.
 *
 * WARNING: Never enable this endpoint in production! A real system must verify mailbox ownership
 * via OTP / magic link before issuing a signup session token.
 */
@RestController
@RequestMapping("/api/v1/dev")
@ConditionalOnProperty(name = "app.auth.dev-token-enabled", havingValue = "true")
public class DevSessionController {

    private static final Logger log = LoggerFactory.getLogger(DevSessionController.class);

    private final SignupSessionService signupSessionService;

    public DevSessionController(SignupSessionService signupSessionService) {
        this.signupSessionService = signupSessionService;
    }

    @PostMapping("/signup-session")
    public ResponseEntity<?> createTestSignupSession(
            @Valid @RequestBody EmailAvailabilityRequest request,
            HttpServletRequest httpRequest
    ) {
        if (!isDirectLoopbackRequest(httpRequest)) {
            log.warn("Blocked non-local or proxied request to TEST-ONLY dev signup-session endpoint.");
            ErrorResponse error = new ErrorResponse(
                    "FORBIDDEN",
                    "FORBIDDEN_NON_LOCAL_REQUEST",
                    "TEST-ONLY dev signup session endpoint accepts direct local loopback requests only.",
                    false
            );
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error);
        }

        String normalizedEmail = IdentifierNormalizer.normalizeEmail(request.email());
        String token = signupSessionService.issueDevSessionToken(normalizedEmail);
        VerifiedSignupSession session = signupSessionService.parseAndVerify(token);

        return ResponseEntity.ok(Map.of(
                "sessionId", session.sessionId(),
                "verifiedEmail", session.canonicalEmail(),
                "expiresAt", session.expiresAt().toString(),
                "token", token,
                "authorizationHeader", "Bearer " + token,
                "issuedAt", Instant.now().toString(),
                "warning", "TEST-ONLY local verification token. Do NOT enable in production."
        ));
    }

    static boolean isDirectLoopbackRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        // Reject forwarded/proxied requests so a reverse proxy cannot expose this local test endpoint.
        String xff = request.getHeader("X-Forwarded-For");
        String forwarded = request.getHeader("Forwarded");
        String realIp = request.getHeader("X-Real-IP");
        if (isNonBlank(xff) || isNonBlank(forwarded) || isNonBlank(realIp)) {
            return false;
        }
        String remoteAddr = request.getRemoteAddr();
        if (!isNonBlank(remoteAddr)) {
            return false;
        }
        try {
            return InetAddress.getByName(remoteAddr.trim()).isLoopbackAddress();
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static boolean isNonBlank(String value) {
        return value != null && !value.isBlank();
    }
}
