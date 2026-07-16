package com.zoyluo.minecraftmap.client.render;

import java.util.Objects;

public record HudMarker(double x, double z, int argb, String iconId, boolean deathPoint) {
    public HudMarker {
        iconId = deathPoint
                ? WaypointMarkerRenderer.DEATH_ICON_ID
                : Objects.requireNonNull(iconId, "iconId");
    }

    /** Source-compatible default for callers created before HUD icon rendering was introduced. */
    public HudMarker(double x, double z, int argb, boolean deathPoint) {
        this(
                x,
                z,
                argb,
                deathPoint ? WaypointMarkerRenderer.DEATH_ICON_ID : WaypointMarkerRenderer.MARKER_ICON_ID,
                deathPoint
        );
    }
}
