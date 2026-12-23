package com.omkar.accounts.controller;

import com.omkar.accounts.dto.EmailAvailabilityRequest;
import com.omkar.accounts.service.SignupSessionService;
import com.omkar.accounts.service.VerifiedSignupSession;
import com.omkar.accounts.util.IdentifierNormalizer;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * TEST-ONLY local helper controller to simulate a verified signup session (email ownership proof)
 * for Postman and automated demos. Active ONLY when app.auth.dev-token-enabled=true.
 *
 * WARNING: Never enable this endpoint in production! A real system must verify mailbox ownership
 * via OTP / magic link before issuing a signup session token.
 */
@RestController
@RequestMapping("/api/v1/dev")
@ConditionalOnProperty(name = "app.auth.dev-token-enabled", havingValue = "true")
public class DevSessionController {

    private final SignupSessionService signupSessionService;

    public DevSessionController(SignupSessionService signupSessionService) {
        this.signupSessionService = signupSessionService;
    }

    @PostMapping("/signup-session")
    public ResponseEntity<Map<String, Object>> createTestSignupSession(
            @Valid @RequestBody EmailAvailabilityRequest request
    ) {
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
}
