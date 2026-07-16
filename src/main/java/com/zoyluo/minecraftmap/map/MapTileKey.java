package com.zoyluo.minecraftmap.map;

import com.zoyluo.minecraftmap.MapConstants;

import java.util.Objects;

public record MapTileKey(String profileId, String dimensionId, MapLayer layer, int tileX, int tileZ) {
    public MapTileKey {
        requireStableText(profileId, "profileId");
        requireStableText(dimensionId, "dimensionId");
        Objects.requireNonNull(layer, "layer");
    }

    public static MapTileKey forBlock(
            String profileId,
            String dimensionId,
            MapLayer layer,
            int blockX,
            int blockZ
    ) {
        return new MapTileKey(
                profileId,
                dimensionId,
                layer,
                Math.floorDiv(blockX, MapConstants.TILE_SIZE),
                Math.floorDiv(blockZ, MapConstants.TILE_SIZE)
        );
    }

    public int localX(int blockX) {
        return Math.floorMod(blockX, MapConstants.TILE_SIZE);
    }

    public int localZ(int blockZ) {
        return Math.floorMod(blockZ, MapConstants.TILE_SIZE);
    }

    private static void requireStableText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 256) {
            throw new IllegalArgumentException(name + " must be non-empty and at most 256 characters");
        }
    }
}
