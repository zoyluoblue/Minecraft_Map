package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.radar.RadarPoint;

import java.util.List;

public record HudMapState(
        boolean ready,
        boolean enabled,
        String profileId,
        String dimensionId,
        MapLayer layer,
        double playerX,
        double playerY,
        double playerZ,
        float playerYaw,
        int size,
        int margin,
        double blocksPerLogicalPixel,
        int opacity,
        Shape shape,
        Position position,
        boolean rotateWithPlayer,
        boolean border,
        boolean showCoordinates,
        boolean showCardinals,
        boolean showBiome,
        boolean showHeight,
        boolean showChunkBoundaries,
        boolean showWaypointDistance,
        String biomeId,
        boolean privacyMode,
        long contentRevision,
        List<RadarPoint> radar,
        List<HudMarker> markers
) {
    public enum Shape { SQUARE, CIRCLE }
    public enum Position { TOP_LEFT, TOP_RIGHT, TOP_CENTER, BOTTOM_CENTER, BOTTOM_LEFT, BOTTOM_RIGHT }

    public HudMapState {
        biomeId = java.util.Objects.requireNonNull(biomeId, "biomeId");
        radar = List.copyOf(radar);
        markers = List.copyOf(markers);
    }
}
