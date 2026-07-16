package com.zoyluo.minecraftmap.waypoint;

import java.util.Objects;
import java.util.UUID;

/** Stable metadata for a player-created waypoint group. */
public record WaypointGroup(String id, String displayName) {
    public WaypointGroup {
        id = WaypointValidation.requireCustomGroupId(id);
        displayName = WaypointValidation.requireGroupDisplayName(displayName);
    }

    public static WaypointGroup create(String displayName) {
        return new WaypointGroup("custom-" + UUID.randomUUID(), displayName);
    }

    public WaypointGroup withDisplayName(String newDisplayName) {
        if (Objects.equals(displayName, newDisplayName)) {
            return this;
        }
        return new WaypointGroup(id, newDisplayName);
    }
}
