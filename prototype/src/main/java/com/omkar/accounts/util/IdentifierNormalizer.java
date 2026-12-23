package com.omkar.accounts.util;

import com.omkar.accounts.exception.InvalidInputException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Policy v1 identifier normalization and validation matching ../design-document.md Section 5:
 * - Username: trim, ASCII [A-Za-z0-9_], 3..30 chars, lowercase with Locale.ROOT.
 *   Canonical key: "u:<normalized_username>".
 * - Email: trim, bounded ASCII subset, max 254 chars, lowercase domain with Locale.ROOT,
 *   PRESERVE local-part case. No dot stripping or plus-tag removal.
 *   Canonical key: "e:<local_part>@<lowercased_domain>".
 * - Idempotency-Key: trim, ASCII [A-Za-z0-9._:-], 8..128 chars.
 */
public final class IdentifierNormalizer {

    public static final String USERNAME_PREFIX = "u:";
    public static final String EMAIL_PREFIX = "e:";

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,30}$");
    private static final Pattern EMAIL_LOCAL_PATTERN = Pattern.compile("^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+$");
    private static final Pattern DOMAIN_LABEL_PATTERN = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$");
    private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{8,128}$");

    private static final int MAX_EMAIL_LENGTH = 254;
    private static final int MAX_LOCAL_PART_LENGTH = 64;

    private IdentifierNormalizer() {
    }

    public static String normalizeUsername(String raw) {
        if (raw == null) {
            throw new InvalidInputException("Username is required.");
        }
        String trimmed = raw.trim();
        if (!USERNAME_PATTERN.matcher(trimmed).matches()) {
            throw new InvalidInputException("Username must be 3-30 ASCII letters, digits, or underscores.");
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    public static String toCanonicalUsernameKey(String normalizedUsername) {
        return USERNAME_PREFIX + normalizedUsername;
    }

    public static String normalizeEmail(String raw) {
        if (raw == null) {
            throw new InvalidInputException("Email is required.");
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_EMAIL_LENGTH) {
            throw new InvalidInputException("Email length must be between 1 and 254 characters.");
        }
        int atIndex = trimmed.indexOf('@');
        if (atIndex <= 0 || atIndex != trimmed.lastIndexOf('@') || atIndex == trimmed.length() - 1) {
            throw new InvalidInputException("Email must contain a single '@' separating local part and domain.");
        }

        String localPart = trimmed.substring(0, atIndex);
        String domainPart = trimmed.substring(atIndex + 1);

        if (localPart.length() > MAX_LOCAL_PART_LENGTH
                || localPart.startsWith(".")
                || localPart.endsWith(".")
                || localPart.contains("..")
                || !EMAIL_LOCAL_PATTERN.matcher(localPart).matches()) {
            throw new InvalidInputException("Email local part contains unsupported characters or format.");
        }

        String lowerDomain = domainPart.toLowerCase(Locale.ROOT);
        String[] labels = lowerDomain.split("\\.", -1);
        if (labels.length < 2) {
            throw new InvalidInputException("Email domain must contain at least one dot.");
        }
        for (String label : labels) {
            if (!DOMAIN_LABEL_PATTERN.matcher(label).matches()) {
                throw new InvalidInputException("Email domain contains unsupported characters or format.");
            }
        }

        // Policy v1: preserve local-part case, lowercase domain only; no dot/plus stripping.
        return localPart + "@" + lowerDomain;
    }

    public static String toCanonicalEmailKey(String normalizedEmail) {
        return EMAIL_PREFIX + normalizedEmail;
    }

    public static String normalizeIdempotencyKey(String raw) {
        if (raw == null) {
            throw new InvalidInputException("Idempotency-Key header is required.");
        }
        String trimmed = raw.trim();
        if (!IDEMPOTENCY_KEY_PATTERN.matcher(trimmed).matches()) {
            throw new InvalidInputException("Idempotency-Key must be 8-128 ASCII characters ([A-Za-z0-9._:-]).");
        }
        return trimmed;
    }
}
