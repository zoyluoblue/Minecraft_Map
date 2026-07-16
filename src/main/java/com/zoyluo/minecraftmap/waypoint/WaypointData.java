package com.zoyluo.minecraftmap.waypoint;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public record WaypointData(
        List<Waypoint> waypoints,
        Optional<DeathPoint> latestDeath,
        List<WaypointGroup> customGroups
) {
    public static final int MAX_CUSTOM_GROUPS = 128;

    public WaypointData {
        Objects.requireNonNull(waypoints, "waypoints");
        latestDeath = Objects.requireNonNull(latestDeath, "latestDeath");
        Objects.requireNonNull(customGroups, "customGroups");
        if (waypoints.size() > WaypointValidation.MAX_WAYPOINTS) {
            throw new IllegalArgumentException("Waypoint count exceeds the supported limit");
        }
        Set<UUID> ids = new HashSet<>();
        for (Waypoint waypoint : waypoints) {
            Objects.requireNonNull(waypoint, "waypoint");
            if (!ids.add(waypoint.id())) {
                throw new IllegalArgumentException("Waypoint IDs must be unique");
            }
        }
        waypoints = List.copyOf(waypoints);

        if (customGroups.size() > MAX_CUSTOM_GROUPS) {
            throw new IllegalArgumentException("Custom group count exceeds the supported limit");
        }
        Set<String> groupIds = new HashSet<>();
        for (WaypointGroup group : customGroups) {
            Objects.requireNonNull(group, "group");
            if (!groupIds.add(group.id())) {
                throw new IllegalArgumentException("Custom group IDs must be unique");
            }
        }
        customGroups = List.copyOf(customGroups);
    }

    /** Source-compatible constructor for schema-1 data created before custom group metadata. */
    public WaypointData(List<Waypoint> waypoints, Optional<DeathPoint> latestDeath) {
        this(waypoints, latestDeath, List.of());
    }

    public static WaypointData empty() {
        return new WaypointData(List.of(), Optional.empty(), List.of());
    }
}
