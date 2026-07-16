package com.zoyluo.minecraftmap.waypoint;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Finds the nearest same-dimension waypoint within one full three-dimensional block. */
public final class DuplicateWaypointFinder {
    public static final double MAX_DUPLICATE_DISTANCE_BLOCKS = 1.0D;

    private static final double MAX_DUPLICATE_DISTANCE_SQUARED =
            MAX_DUPLICATE_DISTANCE_BLOCKS * MAX_DUPLICATE_DISTANCE_BLOCKS;

    private DuplicateWaypointFinder() {
    }

    public static Optional<Match> findDuplicate(
            Collection<Waypoint> waypoints,
            String dimensionId,
            double x,
            double y,
            double z
    ) {
        return findDuplicate(waypoints, dimensionId, new CoordinateParser.Coordinates(x, y, z), null);
    }

    public static Optional<Match> findDuplicate(
            Collection<Waypoint> waypoints,
            String dimensionId,
            double x,
            double y,
            double z,
            UUID excludedWaypointId
    ) {
        return findDuplicate(
                waypoints,
                dimensionId,
                new CoordinateParser.Coordinates(x, y, z),
                excludedWaypointId
        );
    }

    public static Optional<Match> findDuplicate(
            Collection<Waypoint> waypoints,
            String dimensionId,
            CoordinateParser.Coordinates coordinates,
            UUID excludedWaypointId
    ) {
        Objects.requireNonNull(waypoints, "waypoints");
        String validatedDimensionId = WaypointValidation.requireDimensionId(dimensionId);
        CoordinateParser.Coordinates target = Objects.requireNonNull(coordinates, "coordinates");
        if (waypoints.size() > WaypointValidation.MAX_WAYPOINTS) {
            throw new IllegalArgumentException("Waypoint count exceeds the supported limit");
        }

        Waypoint closest = null;
        double closestDistanceSquared = Double.POSITIVE_INFINITY;
        int visited = 0;
        for (Waypoint waypoint : waypoints) {
            if (++visited > WaypointValidation.MAX_WAYPOINTS) {
                throw new IllegalArgumentException("Waypoint count exceeds the supported limit");
            }
            Objects.requireNonNull(waypoint, "waypoint");
            if (waypoint.id().equals(excludedWaypointId)
                    || !waypoint.dimensionId().equals(validatedDimensionId)) {
                continue;
            }
            double deltaX = waypoint.x() - target.x();
            double deltaY = waypoint.y() - target.y();
            double deltaZ = waypoint.z() - target.z();
            double distanceSquared = deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
            if (distanceSquared > MAX_DUPLICATE_DISTANCE_SQUARED) {
                continue;
            }
            if (closest == null
                    || distanceSquared < closestDistanceSquared
                    || (Double.compare(distanceSquared, closestDistanceSquared) == 0
                    && waypoint.id().toString().compareTo(closest.id().toString()) < 0)) {
                closest = waypoint;
                closestDistanceSquared = distanceSquared;
            }
        }
        return closest == null
                ? Optional.empty()
                : Optional.of(new Match(closest, Math.sqrt(closestDistanceSquared)));
    }

    public record Match(Waypoint waypoint, double distanceBlocks) {
        public Match {
            Objects.requireNonNull(waypoint, "waypoint");
            if (!Double.isFinite(distanceBlocks)
                    || distanceBlocks < 0.0D
                    || distanceBlocks > MAX_DUPLICATE_DISTANCE_BLOCKS) {
                throw new IllegalArgumentException("Duplicate distance is outside the supported range");
            }
        }
    }
}
