package com.zoyluo.minecraftmap.map;

import java.util.Objects;

public record MapLayer(Kind kind, int index) {
    public enum Kind {
        SURFACE,
        CAVE
    }

    public MapLayer {
        Objects.requireNonNull(kind, "kind");
        if (kind == Kind.SURFACE && index != 0) {
            throw new IllegalArgumentException("Surface layer index must be zero");
        }
    }

    public static MapLayer surface() {
        return new MapLayer(Kind.SURFACE, 0);
    }

    public static MapLayer caveAt(int blockY) {
        return new MapLayer(Kind.CAVE, Math.floorDiv(blockY, 16));
    }

    public int minimumY() {
        if (kind == Kind.SURFACE) {
            throw new IllegalStateException("Surface layers do not have a fixed Y range");
        }
        return index * 16;
    }

    public int maximumY() {
        return minimumY() + 15;
    }

    public String storageName() {
        return kind == Kind.SURFACE ? "surface" : "cave_" + index;
    }
}
