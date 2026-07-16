package com.zoyluo.minecraftmap.client.render;

import java.util.List;

public interface WorldWaypointProvider {
    default boolean worldWaypointsEnabled() {
        return true;
    }

    List<WorldWaypointMarker> visibleWorldMarkers();
}
