package com.zoyluo.minecraftmap.capture;

import com.zoyluo.minecraftmap.map.MapSample;

/** Low-cost color path without slope, water-depth, or roof shading. */
public final class FastColorizer {
    public MapSample colorize(ChunkMapSnapshot snapshot, int localX, int localZ) {
        int index = snapshot.index(localX, localZ);
        byte flags = snapshot.flagsAt(index);
        if ((flags & MapSample.FLAG_EXPLORED) == 0) {
            return new MapSample(
                    0xFF000000,
                    snapshot.heightAt(index),
                    stable(snapshot.biomeIdAt(index)),
                    stable(snapshot.blockIdAt(index)),
                    (byte) 0,
                    flags
            );
        }
        int tint = snapshot.tintRgbAt(index);
        int rgb = tint >= 0 ? tint : snapshot.baseRgbAt(index);
        return new MapSample(
                0xFF000000 | rgb & 0x00FFFFFF,
                snapshot.heightAt(index),
                stable(snapshot.biomeIdAt(index)),
                stable(snapshot.blockIdAt(index)),
                snapshot.waterDepthAt(index),
                flags
        );
    }

    private static String stable(String value) {
        return value == null || value.isBlank() ? "minecraft:unknown" : value;
    }
}
