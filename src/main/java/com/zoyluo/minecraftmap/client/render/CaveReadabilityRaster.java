package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.Objects;

/** Adds one non-persistent screen-pixel outline around captured cave-floor pixels. */
final class CaveReadabilityRaster {
    static final byte PROTECTED = 0;
    static final byte ELIGIBLE = 1;
    static final byte SOURCE = 2;

    private CaveReadabilityRaster() {
    }

    static boolean appliesTo(MapLayer layer) {
        return Objects.requireNonNull(layer, "layer").kind() == MapLayer.Kind.CAVE;
    }

    /**
     * Mutates only {@link #ELIGIBLE} pixels adjacent to an original {@link #SOURCE} pixel.
     * The state grid is immutable, so generated outline pixels can never expand again.
     */
    static int apply(int[] argb, byte[] states, int width, int height) {
        Objects.requireNonNull(argb, "argb");
        Objects.requireNonNull(states, "states");
        if (width <= 0 || height <= 0 || argb.length != width * height || states.length != argb.length) {
            throw new IllegalArgumentException("cave readability raster dimensions do not match its buffers");
        }

        int outlined = 0;
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int index = z * width + x;
                if (states[index] != ELIGIBLE) {
                    continue;
                }
                int sourceColor = brightestAdjacentSource(argb, states, width, height, x, z);
                if (sourceColor == 0) {
                    continue;
                }
                argb[index] = outlineColor(sourceColor);
                outlined++;
            }
        }
        return outlined;
    }

    private static int brightestAdjacentSource(
            int[] argb,
            byte[] states,
            int width,
            int height,
            int x,
            int z
    ) {
        int selected = 0;
        int selectedLuminance = -1;
        for (int dz = -1; dz <= 1; dz++) {
            int neighborZ = z + dz;
            if (neighborZ < 0 || neighborZ >= height) {
                continue;
            }
            for (int dx = -1; dx <= 1; dx++) {
                int neighborX = x + dx;
                if ((dx == 0 && dz == 0) || neighborX < 0 || neighborX >= width) {
                    continue;
                }
                int neighborIndex = neighborZ * width + neighborX;
                if (states[neighborIndex] != SOURCE) {
                    continue;
                }
                int candidate = argb[neighborIndex];
                int luminance = ((candidate >>> 16) & 0xFF) * 3
                        + ((candidate >>> 8) & 0xFF) * 6
                        + (candidate & 0xFF);
                if (luminance > selectedLuminance) {
                    selected = candidate;
                    selectedLuminance = luminance;
                }
            }
        }
        return selected;
    }

    private static int outlineColor(int source) {
        int red = Math.max(28, ((source >>> 16) & 0xFF) * 5 / 8);
        int green = Math.max(32, ((source >>> 8) & 0xFF) * 5 / 8);
        int blue = Math.max(36, (source & 0xFF) * 5 / 8);
        return 0xFF000000 | red << 16 | green << 8 | blue;
    }
}
