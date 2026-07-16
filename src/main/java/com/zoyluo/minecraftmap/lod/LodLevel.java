package com.zoyluo.minecraftmap.lod;

import java.util.Arrays;
import java.util.Objects;

public record LodLevel(int scale, int width, int height, int[] argb, byte[] coverage) {
    public LodLevel {
        if (scale != 2 && scale != 4 && scale != 8) {
            throw new IllegalArgumentException("LOD scale must be 2, 4, or 8");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("LOD dimensions must be positive");
        }
        int pixels = Math.multiplyExact(width, height);
        Objects.requireNonNull(argb, "argb");
        Objects.requireNonNull(coverage, "coverage");
        if (argb.length != pixels || coverage.length != pixels) {
            throw new IllegalArgumentException("LOD arrays must match the declared dimensions");
        }
        argb = Arrays.copyOf(argb, pixels);
        coverage = Arrays.copyOf(coverage, pixels);
    }

    @Override
    public int[] argb() {
        return Arrays.copyOf(argb, argb.length);
    }

    @Override
    public byte[] coverage() {
        return Arrays.copyOf(coverage, coverage.length);
    }

    public int argbAt(int x, int z) {
        return argb[pixelIndex(x, z)];
    }

    public int coverageAt(int x, int z) {
        return Byte.toUnsignedInt(coverage[pixelIndex(x, z)]);
    }

    public boolean exploredAt(int x, int z) {
        return coverageAt(x, z) != 0;
    }

    private int pixelIndex(int x, int z) {
        if (x < 0 || x >= width || z < 0 || z >= height) {
            throw new IndexOutOfBoundsException("LOD coordinates out of range: " + x + "," + z);
        }
        return z * width + x;
    }
}
