package com.omkar.accounts.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Computes a versioned SHA-256 fingerprint over canonical registration fields so we can
 * safely detect reuse of an Idempotency-Key with a different payload.
 */
public final class PayloadHasher {

    private static final String SCHEMA_VERSION = "v1";

    private PayloadHasher() {
    }

    public static byte[] fingerprintRegistration(String canonicalUsernameKey, String canonicalEmailKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String material = SCHEMA_VERSION + "\n" + canonicalUsernameKey + "\n" + canonicalEmailKey;
            return digest.digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available in JVM.", e);
        }
    }
}
