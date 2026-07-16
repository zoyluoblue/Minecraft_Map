package com.zoyluo.minecraftmap.profile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

public final class SafePathSegment {
    private static final int MAX_SEGMENT_LENGTH = 96;
    private static final int MAX_DIMENSION_ID_LENGTH = 256;
    private static final Pattern SEGMENT = Pattern.compile("[a-z0-9][a-z0-9._-]{0,95}");
    private static final Pattern DIMENSION_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    private SafePathSegment() {
    }

    public static String require(String value, String fieldName) {
        Objects.requireNonNull(value, fieldName);
        if (value.length() > MAX_SEGMENT_LENGTH
                || !SEGMENT.matcher(value).matches()
                || value.contains("..")) {
            throw new IllegalArgumentException(fieldName + " is not a safe path segment");
        }
        return value;
    }

    public static String encodeDimensionId(String dimensionId) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        if (dimensionId.isBlank()
                || dimensionId.length() > MAX_DIMENSION_ID_LENGTH
                || dimensionId.contains("..")
                || !DIMENSION_ID.matcher(dimensionId).matches()) {
            throw new IllegalArgumentException("dimensionId is not a valid stable registry identifier");
        }
        return "d-" + sha256Hex("minecraft_map/dimension/v1\0" + dimensionId);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
