package com.zoyluo.minecraftmap.profile;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public record ProfileCatalog(List<ProfileCatalogEntry> profiles, String lastSelectedManualProfileId) {
    public static final int MAX_PROFILES = 64;

    public ProfileCatalog {
        Objects.requireNonNull(profiles, "profiles");
        if (profiles.isEmpty() || profiles.size() > MAX_PROFILES) {
            throw new IllegalArgumentException("Profile catalog size is outside the supported range");
        }
        Set<String> ids = new HashSet<>();
        boolean selectedActiveProfileExists = false;
        for (ProfileCatalogEntry profile : profiles) {
            Objects.requireNonNull(profile, "profile");
            if (!ids.add(profile.manualProfileId())) {
                throw new IllegalArgumentException("Profile catalog contains duplicate IDs");
            }
            if (profile.manualProfileId().equals(lastSelectedManualProfileId) && !profile.archived()) {
                selectedActiveProfileExists = true;
            }
        }
        lastSelectedManualProfileId = SafePathSegment.require(
                lastSelectedManualProfileId,
                "lastSelectedManualProfileId"
        );
        if (!selectedActiveProfileExists) {
            throw new IllegalArgumentException("Last selected profile must reference an active catalog entry");
        }
        profiles = List.copyOf(profiles);
    }

    public static ProfileCatalog initial(String manualProfileId, long timestamp) {
        ProfileCatalogEntry profile = new ProfileCatalogEntry(
                manualProfileId,
                "",
                timestamp,
                timestamp,
                false
        );
        return new ProfileCatalog(List.of(profile), manualProfileId);
    }
}
