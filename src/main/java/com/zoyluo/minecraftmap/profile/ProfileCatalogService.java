package com.zoyluo.minecraftmap.profile;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

public final class ProfileCatalogService {
    private final LinkedHashMap<String, ProfileCatalogEntry> profiles = new LinkedHashMap<>();
    private String lastSelectedManualProfileId;

    public ProfileCatalogService(ProfileCatalog catalog) {
        restore(catalog);
    }

    public synchronized ProfileCatalog snapshot() {
        return new ProfileCatalog(List.copyOf(profiles.values()), lastSelectedManualProfileId);
    }

    public synchronized ProfileCatalogEntry selectedProfile() {
        return profiles.get(lastSelectedManualProfileId);
    }

    public synchronized ProfileCatalogEntry create(String displayName) {
        return create(displayName, Instant.now().toEpochMilli());
    }

    public synchronized ProfileCatalogEntry create(String displayName, long timestamp) {
        if (profiles.size() >= ProfileCatalog.MAX_PROFILES) {
            throw new IllegalStateException("Profile catalog has reached its limit");
        }
        // Empty is the stable, non-localized marker for an automatically named default profile.
        // ProfileCatalogEntry still validates length and control characters.
        Objects.requireNonNull(displayName, "displayName");
        String id = uniqueManualProfileId();
        ProfileCatalogEntry created = new ProfileCatalogEntry(id, displayName, timestamp, timestamp, false);
        profiles.put(id, created);
        lastSelectedManualProfileId = id;
        return created;
    }

    public synchronized void switchTo(String manualProfileId) {
        ProfileCatalogEntry profile = requireProfile(manualProfileId);
        if (profile.archived()) {
            throw new IllegalStateException("Archived profiles cannot be selected");
        }
        lastSelectedManualProfileId = profile.manualProfileId();
    }

    public synchronized ProfileCatalogEntry rename(String manualProfileId, String displayName, long timestamp) {
        requireTimestamp(timestamp);
        requireUserDisplayName(displayName);
        ProfileCatalogEntry renamed = requireProfile(manualProfileId).renamed(displayName, timestamp);
        profiles.put(manualProfileId, renamed);
        return renamed;
    }

    public synchronized ProfileCatalogEntry archive(String manualProfileId, long timestamp) {
        requireTimestamp(timestamp);
        ProfileCatalogEntry profile = requireProfile(manualProfileId);
        if (profile.archived()) {
            return profile;
        }
        long activeProfiles = profiles.values().stream().filter(candidate -> !candidate.archived()).count();
        if (activeProfiles <= 1) {
            throw new IllegalStateException("At least one active map profile must remain");
        }
        ProfileCatalogEntry archived = profile.withArchived(true, timestamp);
        profiles.put(manualProfileId, archived);
        if (manualProfileId.equals(lastSelectedManualProfileId)) {
            lastSelectedManualProfileId = profiles.values().stream()
                    .filter(candidate -> !candidate.archived())
                    .findFirst()
                    .orElseThrow()
                    .manualProfileId();
        }
        return archived;
    }

    public synchronized ProfileCatalogEntry unarchive(String manualProfileId, long timestamp) {
        requireTimestamp(timestamp);
        ProfileCatalogEntry restored = requireProfile(manualProfileId).withArchived(false, timestamp);
        profiles.put(manualProfileId, restored);
        return restored;
    }

    public synchronized List<ProfileCatalogEntry> activeProfiles() {
        return profiles.values().stream().filter(profile -> !profile.archived()).toList();
    }

    /** Restores an already validated snapshot after a multi-step catalog operation fails. */
    public synchronized void restore(ProfileCatalog catalog) {
        Objects.requireNonNull(catalog, "catalog");
        profiles.clear();
        for (ProfileCatalogEntry profile : catalog.profiles()) {
            profiles.put(profile.manualProfileId(), profile);
        }
        lastSelectedManualProfileId = catalog.lastSelectedManualProfileId();
    }

    private ProfileCatalogEntry requireProfile(String manualProfileId) {
        String safeId = SafePathSegment.require(manualProfileId, "manualProfileId");
        ProfileCatalogEntry profile = profiles.get(safeId);
        if (profile == null) {
            throw new IllegalArgumentException("Unknown map profile ID");
        }
        return profile;
    }

    private String uniqueManualProfileId() {
        for (int attempt = 0; attempt < 8; attempt++) {
            String candidate = ProfileIdentity.newManualProfileId();
            if (!profiles.containsKey(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique map profile ID");
    }

    private static void requireTimestamp(long timestamp) {
        if (timestamp < 0) {
            throw new IllegalArgumentException("Profile timestamp cannot be negative");
        }
    }

    private static void requireUserDisplayName(String displayName) {
        Objects.requireNonNull(displayName, "displayName");
        if (displayName.isBlank()) {
            throw new IllegalArgumentException("User profile display name cannot be blank");
        }
    }
}
