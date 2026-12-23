package com.omkar.accounts.util;

import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Converts UUIDv4 identifiers to and from compact 16-byte arrays (BYTES(16) in Spanner).
 */
public final class UuidBytesUtil {

    private UuidBytesUtil() {
    }

    public static byte[] newRandomUuidBytes() {
        return toBytes(UUID.randomUUID());
    }

    public static byte[] toBytes(UUID uuid) {
        ByteBuffer buffer = ByteBuffer.allocate(16);
        buffer.putLong(uuid.getMostSignificantBits());
        buffer.putLong(uuid.getLeastSignificantBits());
        return buffer.array();
    }

    public static String toUuidString(byte[] bytes) {
        if (bytes == null || bytes.length != 16) {
            throw new IllegalArgumentException("Expected 16 bytes for UUID.");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        long msb = buffer.getLong();
        long lsb = buffer.getLong();
        return new UUID(msb, lsb).toString();
    }
}
