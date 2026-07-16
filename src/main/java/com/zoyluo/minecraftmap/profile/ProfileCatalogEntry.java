package com.zoyluo.minecraftmap.profile;

import java.util.Objects;

public record ProfileCatalogEntry(
        String manualProfileId,
        String displayName,
        long createdAtEpochMillis,
        long updatedAtEpochMillis,
        boolean archived
) {
    public static final int MAX_DISPLAY_NAME_LENGTH = 64;

    public ProfileCatalogEntry {
        manualProfileId = SafePathSegment.require(manualProfileId, "manualProfileId");
        displayName = validateDisplayName(displayName);
        if (createdAtEpochMillis < 0 || updatedAtEpochMillis < createdAtEpochMillis) {
            throw new IllegalArgumentException("Profile timestamps are invalid");
        }
    }

    public ProfileCatalogEntry renamed(String newDisplayName, long timestamp) {
        return new ProfileCatalogEntry(
                manualProfileId,
                newDisplayName,
                createdAtEpochMillis,
                Math.max(updatedAtEpochMillis, timestamp),
                archived
        );
    }

    public ProfileCatalogEntry withArchived(boolean value, long timestamp) {
        return new ProfileCatalogEntry(
                manualProfileId,
                displayName,
                createdAtEpochMillis,
                Math.max(updatedAtEpochMillis, timestamp),
                value
        );
    }

    private static String validateDisplayName(String value) {
        Objects.requireNonNull(value, "displayName");
        if (value.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new IllegalArgumentException("displayName exceeds the supported length");
        }
        value.codePoints().forEach(codePoint -> {
            if (Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException("displayName contains control characters");
            }
        });
        return value;
    }
}
