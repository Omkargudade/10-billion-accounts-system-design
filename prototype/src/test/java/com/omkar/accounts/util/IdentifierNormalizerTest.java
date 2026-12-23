package com.omkar.accounts.util;

import com.omkar.accounts.exception.InvalidInputException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdentifierNormalizerTest {

    @Test
    void normalizesUsernameToLowercaseAndTrims() {
        assertEquals("alice_01", IdentifierNormalizer.normalizeUsername("  Alice_01  "));
        assertEquals("u:alice_01", IdentifierNormalizer.toCanonicalUsernameKey("alice_01"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "ab", "a@b", "user-name", "user name", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void rejectsInvalidUsernames(String input) {
        assertThrows(InvalidInputException.class, () -> IdentifierNormalizer.normalizeUsername(input));
    }

    @Test
    void lowercasesEmailDomainAndPreservesLocalPartCase() {
        // Policy v1 from design-document.md: lowercase domain, preserve local-part case,
        // no dot stripping and no plus-tag removal.
        assertEquals("Alice.Smith+tag@example.com", IdentifierNormalizer.normalizeEmail("  Alice.Smith+tag@EXAMPLE.COM "));
        assertEquals("e:Alice.Smith+tag@example.com", IdentifierNormalizer.toCanonicalEmailKey("Alice.Smith+tag@example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "no-at-sign.example.com",
            "a@b@example.com",
            ".leadingdot@example.com",
            "trailingdot.@example.com",
            "double..dot@example.com",
            "alice@localhost",
            "alice@-bad.com",
            "alice@bad-.com",
            "alice@exam ple.com"
    })
    void rejectsInvalidEmails(String input) {
        assertThrows(InvalidInputException.class, () -> IdentifierNormalizer.normalizeEmail(input));
    }

    @Test
    void validatesIdempotencyKey() {
        assertEquals("req-key-12345678", IdentifierNormalizer.normalizeIdempotencyKey("  req-key-12345678 "));
        assertThrows(InvalidInputException.class, () -> IdentifierNormalizer.normalizeIdempotencyKey("short"));
        assertThrows(InvalidInputException.class, () -> IdentifierNormalizer.normalizeIdempotencyKey("bad key with spaces"));
    }
}
