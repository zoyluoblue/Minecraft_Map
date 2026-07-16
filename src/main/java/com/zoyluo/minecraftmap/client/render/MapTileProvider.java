package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.util.Optional;

public interface MapTileProvider {
    Optional<MapTileSnapshot> active(MapTileKey key);

    void request(MapTileKey key);
}
