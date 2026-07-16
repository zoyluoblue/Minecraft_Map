package com.zoyluo.minecraftmap.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

public final class StablePathNames {
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}");
    private StablePathNames() {
    }

    public static String sha256Prefix(String value) {
        Objects.requireNonNull(value, "value");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static String requireSafeSegment(String value, String name) {
        Objects.requireNonNull(value, name);
        if (!SAFE_SEGMENT.matcher(value).matches() || value.contains("..")) {
            throw new IllegalArgumentException(name + " is not a safe path segment");
        }
        return value;
    }
}
