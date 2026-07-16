package com.zoyluo.minecraftmap.client.render;

import java.util.Optional;

public interface HudViewProvider extends MapTileProvider {
    default boolean hudEnabled() {
        return true;
    }

    Optional<HudMapState> hudState();
}
