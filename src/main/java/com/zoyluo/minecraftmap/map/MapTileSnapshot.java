package com.zoyluo.minecraftmap.map;

import com.zoyluo.minecraftmap.MapConstants;

import java.util.List;
import java.util.Objects;
import java.util.Arrays;

public record MapTileSnapshot(
        MapTileKey key,
        long revision,
        int[] argb,
        short[] height,
        short[] biomeIndex,
        short[] blockIndex,
        byte[] waterDepth,
        byte[] flags,
        List<String> biomePalette,
        List<String> blockPalette
) {
    public MapTileSnapshot {
        Objects.requireNonNull(key, "key");
        if (revision < 0L) {
            throw new IllegalArgumentException("revision cannot be negative");
        }
        requireLength(argb, "argb");
        requireLength(height, "height");
        requireLength(biomeIndex, "biomeIndex");
        requireLength(blockIndex, "blockIndex");
        requireLength(waterDepth, "waterDepth");
        requireLength(flags, "flags");
        biomePalette = List.copyOf(biomePalette);
        blockPalette = List.copyOf(blockPalette);
        if (biomePalette.isEmpty() || blockPalette.isEmpty()) {
            throw new IllegalArgumentException("Palettes must contain an unknown entry");
        }
        argb = Arrays.copyOf(argb, argb.length);
        height = Arrays.copyOf(height, height.length);
        biomeIndex = Arrays.copyOf(biomeIndex, biomeIndex.length);
        blockIndex = Arrays.copyOf(blockIndex, blockIndex.length);
        waterDepth = Arrays.copyOf(waterDepth, waterDepth.length);
        flags = Arrays.copyOf(flags, flags.length);
    }

    @Override
    public int[] argb() {
        return Arrays.copyOf(argb, argb.length);
    }

    @Override
    public short[] height() {
        return Arrays.copyOf(height, height.length);
    }

    @Override
    public short[] biomeIndex() {
        return Arrays.copyOf(biomeIndex, biomeIndex.length);
    }

    @Override
    public short[] blockIndex() {
        return Arrays.copyOf(blockIndex, blockIndex.length);
    }

    @Override
    public byte[] waterDepth() {
        return Arrays.copyOf(waterDepth, waterDepth.length);
    }

    @Override
    public byte[] flags() {
        return Arrays.copyOf(flags, flags.length);
    }

    public long estimatedBytes() {
        long arrays = (long) MapConstants.TILE_PIXELS * (Integer.BYTES + Short.BYTES * 3L + Byte.BYTES * 2L);
        long palettes = biomePalette.stream().mapToLong(value -> 40L + value.length() * 2L).sum()
                + blockPalette.stream().mapToLong(value -> 40L + value.length() * 2L).sum();
        return arrays + palettes;
    }

    public MapSample sample(int localX, int localZ) {
        int pixel = pixelIndex(localX, localZ);
        return new MapSample(
                argb[pixel],
                height[pixel],
                paletteValue(biomePalette, biomeIndex[pixel]),
                paletteValue(blockPalette, blockIndex[pixel]),
                waterDepth[pixel],
                flags[pixel]
        );
    }

    public int argbAt(int localX, int localZ) {
        return argb[pixelIndex(localX, localZ)];
    }

    public boolean exploredAt(int localX, int localZ) {
        return (flags[pixelIndex(localX, localZ)] & MapSample.FLAG_EXPLORED) != 0;
    }

    private static int pixelIndex(int localX, int localZ) {
        if (localX < 0 || localX >= MapConstants.TILE_SIZE || localZ < 0 || localZ >= MapConstants.TILE_SIZE) {
            throw new IndexOutOfBoundsException("Tile coordinates out of range: " + localX + "," + localZ);
        }
        return localZ * MapConstants.TILE_SIZE + localX;
    }

    private static String paletteValue(List<String> palette, short rawIndex) {
        int index = Short.toUnsignedInt(rawIndex);
        return index < palette.size() ? palette.get(index) : palette.getFirst();
    }

    private static void requireLength(Object array, String name) {
        Objects.requireNonNull(array, name);
        int length = java.lang.reflect.Array.getLength(array);
        if (length != MapConstants.TILE_PIXELS) {
            throw new IllegalArgumentException(name + " length must be " + MapConstants.TILE_PIXELS + ", got " + length);
        }
    }
}
