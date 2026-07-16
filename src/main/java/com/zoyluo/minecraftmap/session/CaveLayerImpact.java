package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.List;

/** Maps one block change to the bounded cave layers whose capture window can read it. */
final class CaveLayerImpact {
    private CaveLayerImpact() {
    }

    static List<MapLayer> affectedByBlockChange(int blockY) {
        int changedBand = MapLayer.caveAt(blockY).index();
        return List.of(
                new MapLayer(MapLayer.Kind.CAVE, changedBand - 1),
                new MapLayer(MapLayer.Kind.CAVE, changedBand),
                new MapLayer(MapLayer.Kind.CAVE, changedBand + 1)
        );
    }
}
