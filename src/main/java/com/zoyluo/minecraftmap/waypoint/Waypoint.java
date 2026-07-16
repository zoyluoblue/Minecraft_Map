package com.zoyluo.minecraftmap.waypoint;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record Waypoint(
        UUID id,
        String name,
        int colorRgb,
        String iconId,
        String group,
        String dimensionId,
        double x,
        double y,
        double z,
        boolean visible,
        boolean favorite,
        long createdAtEpochMillis
) {
    public Waypoint {
        Objects.requireNonNull(id, "id");
        name = WaypointValidation.requireName(name);
        colorRgb = WaypointValidation.requireColor(colorRgb);
        iconId = WaypointValidation.requireIconId(iconId);
        group = WaypointValidation.requireGroup(group);
        dimensionId = WaypointValidation.requireDimensionId(dimensionId);
        x = WaypointValidation.requireCoordinate(x, "x");
        y = WaypointValidation.requireCoordinate(y, "y");
        z = WaypointValidation.requireCoordinate(z, "z");
        createdAtEpochMillis = WaypointValidation.requireTimestamp(createdAtEpochMillis, "createdAtEpochMillis");
    }

    /**
     * Source-compatible constructor for schema-1 callers created before favorites were added.
     */
    public Waypoint(
            UUID id,
            String name,
            int colorRgb,
            String iconId,
            String group,
            String dimensionId,
            double x,
            double y,
            double z,
            boolean visible,
            long createdAtEpochMillis
    ) {
        this(
                id,
                name,
                colorRgb,
                iconId,
                group,
                dimensionId,
                x,
                y,
                z,
                visible,
                false,
                createdAtEpochMillis
        );
    }

    public static Waypoint create(
            String name,
            int colorRgb,
            String iconId,
            String group,
            String dimensionId,
            double x,
            double y,
            double z
    ) {
        return new Waypoint(
                UUID.randomUUID(),
                name,
                colorRgb,
                iconId,
                group,
                dimensionId,
                x,
                y,
                z,
                true,
                false,
                Instant.now().toEpochMilli()
        );
    }

    public Waypoint withVisible(boolean newVisible) {
        if (visible == newVisible) {
            return this;
        }
        return new Waypoint(
                id,
                name,
                colorRgb,
                iconId,
                group,
                dimensionId,
                x,
                y,
                z,
                newVisible,
                favorite,
                createdAtEpochMillis
        );
    }

    public Waypoint withFavorite(boolean newFavorite) {
        if (favorite == newFavorite) {
            return this;
        }
        return copy(name, colorRgb, iconId, group, dimensionId, x, y, z, visible, newFavorite);
    }

    public Waypoint withGroup(String newGroup) {
        if (Objects.equals(group, newGroup)) {
            return this;
        }
        return copy(name, colorRgb, iconId, newGroup, dimensionId, x, y, z, visible, favorite);
    }

    public Waypoint withColor(int newColorRgb) {
        if (colorRgb == newColorRgb) {
            return this;
        }
        return copy(name, newColorRgb, iconId, group, dimensionId, x, y, z, visible, favorite);
    }

    public Waypoint withName(String newName) {
        if (Objects.equals(name, newName)) {
            return this;
        }
        return copy(newName, colorRgb, iconId, group, dimensionId, x, y, z, visible, favorite);
    }

    public Waypoint withIcon(String newIconId) {
        if (Objects.equals(iconId, newIconId)) {
            return this;
        }
        return copy(name, colorRgb, newIconId, group, dimensionId, x, y, z, visible, favorite);
    }

    public Waypoint withPosition(
            String newDimensionId,
            double newX,
            double newY,
            double newZ
    ) {
        if (Objects.equals(dimensionId, newDimensionId)
                && Double.compare(x, newX) == 0
                && Double.compare(y, newY) == 0
                && Double.compare(z, newZ) == 0) {
            return this;
        }
        return copy(name, colorRgb, iconId, group, newDimensionId, newX, newY, newZ, visible, favorite);
    }

    private Waypoint copy(
            String newName,
            int newColorRgb,
            String newIconId,
            String newGroup,
            String newDimensionId,
            double newX,
            double newY,
            double newZ,
            boolean newVisible,
            boolean newFavorite
    ) {
        return new Waypoint(
                id,
                newName,
                newColorRgb,
                newIconId,
                newGroup,
                newDimensionId,
                newX,
                newY,
                newZ,
                newVisible,
                newFavorite,
                createdAtEpochMillis
        );
    }
}
