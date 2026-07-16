package com.zoyluo.minecraftmap.map;

import java.util.Objects;

public record MapSample(
        int argb,
        short height,
        String biomeId,
        String blockId,
        byte waterDepth,
        byte flags
) {
    public static final byte FLAG_EXPLORED = 1;
    public static final byte FLAG_LIQUID = 1 << 1;

    public MapSample {
        Objects.requireNonNull(biomeId, "biomeId");
        Objects.requireNonNull(blockId, "blockId");
        if (biomeId.isBlank() || blockId.isBlank()) {
            throw new IllegalArgumentException("Stable identifiers cannot be blank");
        }
    }

    public boolean explored() {
        return (flags & FLAG_EXPLORED) != 0;
    }
}
