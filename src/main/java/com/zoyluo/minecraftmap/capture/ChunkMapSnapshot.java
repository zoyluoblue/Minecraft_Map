package com.zoyluo.minecraftmap.capture;

import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.Arrays;
import java.util.Objects;

public record ChunkMapSnapshot(
        long sessionId,
        String profileId,
        String dimensionId,
        MapLayer layer,
        int chunkX,
        int chunkZ,
        int[] baseRgb,
        int[] tintRgb,
        short[] height,
        byte[] waterDepth,
        byte[] flags,
        String[] biomeId,
        String[] blockId
) {
    public static final int WIDTH = 16;
    public static final int PIXELS = WIDTH * WIDTH;
    /** The selected cave surface has collision-bearing cover in or immediately above its height band. */
    public static final byte FLAG_ROOF = 1 << 2;

    public ChunkMapSnapshot {
        Objects.requireNonNull(profileId, "profileId");
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(layer, "layer");
        requireLength(baseRgb, "baseRgb");
        requireLength(tintRgb, "tintRgb");
        requireLength(height, "height");
        requireLength(waterDepth, "waterDepth");
        requireLength(flags, "flags");
        requireLength(biomeId, "biomeId");
        requireLength(blockId, "blockId");
        baseRgb = Arrays.copyOf(baseRgb, PIXELS);
        tintRgb = Arrays.copyOf(tintRgb, PIXELS);
        height = Arrays.copyOf(height, PIXELS);
        waterDepth = Arrays.copyOf(waterDepth, PIXELS);
        flags = Arrays.copyOf(flags, PIXELS);
        biomeId = Arrays.copyOf(biomeId, PIXELS);
        blockId = Arrays.copyOf(blockId, PIXELS);
    }

    public int index(int localX, int localZ) {
        if (localX < 0 || localX >= WIDTH || localZ < 0 || localZ >= WIDTH) {
            throw new IndexOutOfBoundsException("Chunk map coordinates out of range");
        }
        return localZ * WIDTH + localX;
    }

    @Override
    public int[] baseRgb() {
        return Arrays.copyOf(baseRgb, PIXELS);
    }

    @Override
    public int[] tintRgb() {
        return Arrays.copyOf(tintRgb, PIXELS);
    }

    @Override
    public short[] height() {
        return Arrays.copyOf(height, PIXELS);
    }

    @Override
    public byte[] waterDepth() {
        return Arrays.copyOf(waterDepth, PIXELS);
    }

    @Override
    public byte[] flags() {
        return Arrays.copyOf(flags, PIXELS);
    }

    @Override
    public String[] biomeId() {
        return Arrays.copyOf(biomeId, PIXELS);
    }

    @Override
    public String[] blockId() {
        return Arrays.copyOf(blockId, PIXELS);
    }

    int baseRgbAt(int index) {
        return baseRgb[index];
    }

    int tintRgbAt(int index) {
        return tintRgb[index];
    }

    short heightAt(int index) {
        return height[index];
    }

    byte waterDepthAt(int index) {
        return waterDepth[index];
    }

    byte flagsAt(int index) {
        return flags[index];
    }

    String biomeIdAt(int index) {
        return biomeId[index];
    }

    String blockIdAt(int index) {
        return blockId[index];
    }

    private static void requireLength(Object array, String name) {
        Objects.requireNonNull(array, name);
        if (java.lang.reflect.Array.getLength(array) != PIXELS) {
            throw new IllegalArgumentException(name + " must contain " + PIXELS + " values");
        }
    }
}
