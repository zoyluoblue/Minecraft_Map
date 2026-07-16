package com.zoyluo.minecraftmap.waypoint;

public record DeathPoint(
        String dimensionId,
        double x,
        double y,
        double z,
        long diedAtEpochMillis
) {
    public DeathPoint {
        dimensionId = WaypointValidation.requireDimensionId(dimensionId);
        x = WaypointValidation.requireCoordinate(x, "x");
        y = WaypointValidation.requireCoordinate(y, "y");
        z = WaypointValidation.requireCoordinate(z, "z");
        diedAtEpochMillis = WaypointValidation.requireTimestamp(diedAtEpochMillis, "diedAtEpochMillis");
    }
}
