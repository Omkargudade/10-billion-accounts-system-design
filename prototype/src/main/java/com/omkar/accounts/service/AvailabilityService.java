package com.omkar.accounts.service;

import com.omkar.accounts.dto.AvailabilityResponse;
import com.omkar.accounts.repository.AccountStore;
import com.omkar.accounts.util.IdentifierNormalizer;
import org.springframework.stereotype.Service;

/**
 * Strongly consistent username and email availability checks.
 * Note: An AVAILABLE result is strictly informational and NEVER reserves the identifier.
 */
@Service
public class AvailabilityService {

    private final AccountStore accountStore;
    private final SignupSessionService signupSessionService;

    public AvailabilityService(AccountStore accountStore, SignupSessionService signupSessionService) {
        this.accountStore = accountStore;
        this.signupSessionService = signupSessionService;
    }

    public AvailabilityResponse checkUsername(String rawUsername) {
        String normalized = IdentifierNormalizer.normalizeUsername(rawUsername);
        String canonicalKey = IdentifierNormalizer.toCanonicalUsernameKey(normalized);
        boolean taken = accountStore.isIdentifierTaken(canonicalKey);
        return taken ? AvailabilityResponse.taken() : AvailabilityResponse.available();
    }

    public AvailabilityResponse checkEmail(String rawEmail, String authorizationHeader) {
        String normalized = IdentifierNormalizer.normalizeEmail(rawEmail);
        // Gate exact email membership lookup behind a verified signup session bound to this exact email.
        signupSessionService.verifyAuthorizationForEmail(authorizationHeader, normalized);

        String canonicalKey = IdentifierNormalizer.toCanonicalEmailKey(normalized);
        boolean taken = accountStore.isIdentifierTaken(canonicalKey);
        return taken ? AvailabilityResponse.taken() : AvailabilityResponse.available();
    }
}
