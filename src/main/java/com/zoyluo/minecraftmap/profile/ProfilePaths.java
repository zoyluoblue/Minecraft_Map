package com.zoyluo.minecraftmap.profile;

import java.nio.file.Path;
import java.util.Objects;

public final class ProfilePaths {
    private final Path dataRoot;

    public ProfilePaths(Path dataRoot) {
        this.dataRoot = Objects.requireNonNull(dataRoot, "dataRoot").toAbsolutePath().normalize();
    }

    public Path profileDirectory(ProfileIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        return playerDirectory(new PlayerScopeIdentity(identity.serverId(), identity.playerId()))
                .resolve(identity.profileId());
    }

    public Path playerDirectory(PlayerScopeIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        return resolveContained("profiles", identity.serverId(), identity.playerId());
    }

    public Path catalogFile(PlayerScopeIdentity identity) {
        return playerDirectory(identity).resolve("catalog.json");
    }

    /** Server/player-scoped settings shared by every manual map profile in that catalog. */
    public Path serverConfigDirectory(PlayerScopeIdentity identity) {
        return playerDirectory(identity).resolve("server-settings");
    }

    public Path dimensionDirectory(ProfileIdentity identity, String dimensionId) {
        return resolveContained(
                "profiles",
                identity.serverId(),
                identity.playerId(),
                identity.profileId(),
                "dimensions",
                SafePathSegment.encodeDimensionId(dimensionId)
        );
    }

    public Path configFile(ProfileIdentity identity) {
        return profileDirectory(identity).resolve("config.json");
    }

    public Path waypointFile(ProfileIdentity identity) {
        return profileDirectory(identity).resolve("waypoints.json");
    }

    private Path resolveContained(String... segments) {
        Path resolved = dataRoot;
        for (String segment : segments) {
            resolved = resolved.resolve(SafePathSegment.require(segment, "pathSegment"));
        }
        Path normalized = resolved.normalize();
        if (!normalized.startsWith(dataRoot)) {
            throw new IllegalArgumentException("Resolved path escapes the data root");
        }
        return normalized;
    }
}
