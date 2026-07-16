package com.zoyluo.minecraftmap.waypoint;

import com.zoyluo.minecraftmap.profile.SafePathSegment;

import java.util.Objects;
import java.util.regex.Pattern;

final class WaypointValidation {
    static final int MAX_WAYPOINTS = 10_000;
    static final int MAX_NAME_LENGTH = 128;
    static final int MAX_GROUP_LENGTH = 64;
    static final int MAX_GROUP_DISPLAY_NAME_LENGTH = 64;
    static final int MAX_ICON_LENGTH = 128;
    static final double MAX_ABSOLUTE_COORDINATE = 30_000_000.0;

    private static final Pattern ICON_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
    private static final Pattern CUSTOM_GROUP_ID = Pattern.compile(
            "custom-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    );

    private WaypointValidation() {
    }

    static String requireName(String value) {
        return requireUserText(value, "name", 1, MAX_NAME_LENGTH);
    }

    static String requireGroup(String value) {
        return requireUserText(value, "group", 0, MAX_GROUP_LENGTH);
    }

    static String requireCustomGroupId(String value) {
        Objects.requireNonNull(value, "customGroupId");
        if (!CUSTOM_GROUP_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("customGroupId is not a valid stable identifier");
        }
        return value;
    }

    static String requireGroupDisplayName(String value) {
        return requireUserText(
                value,
                "groupDisplayName",
                1,
                MAX_GROUP_DISPLAY_NAME_LENGTH
        );
    }

    static String requireIconId(String value) {
        Objects.requireNonNull(value, "iconId");
        if (value.isBlank()
                || value.length() > MAX_ICON_LENGTH
                || value.contains("..")
                || !ICON_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("iconId is not a valid stable identifier");
        }
        return value;
    }

    static String requireDimensionId(String value) {
        SafePathSegment.encodeDimensionId(value);
        return value;
    }

    static int requireColor(int colorRgb) {
        if (colorRgb < 0 || colorRgb > 0xFFFFFF) {
            throw new IllegalArgumentException("colorRgb must be between 0x000000 and 0xFFFFFF");
        }
        return colorRgb;
    }

    static double requireCoordinate(double value, String fieldName) {
        if (!Double.isFinite(value) || Math.abs(value) > MAX_ABSOLUTE_COORDINATE) {
            throw new IllegalArgumentException(fieldName + " is outside the supported world range");
        }
        return value;
    }

    static long requireTimestamp(long value, String fieldName) {
        if (value < 0) {
            throw new IllegalArgumentException(fieldName + " cannot be negative");
        }
        return value;
    }

    static String requireQueryText(String value, String fieldName, int maximumLength) {
        if (value == null) {
            return null;
        }
        return requireUserText(value, fieldName, 0, maximumLength);
    }

    private static String requireUserText(
            String value,
            String fieldName,
            int minimumLength,
            int maximumLength
    ) {
        Objects.requireNonNull(value, fieldName);
        if (value.length() < minimumLength || value.length() > maximumLength) {
            throw new IllegalArgumentException(fieldName + " length is outside the supported range");
        }
        if (minimumLength > 0 && value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " cannot be blank");
        }
        value.codePoints().forEach(codePoint -> {
            if (Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException(fieldName + " contains control characters");
            }
        });
        return value;
    }
}
