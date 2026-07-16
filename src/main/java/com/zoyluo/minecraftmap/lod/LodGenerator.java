package com.zoyluo.minecraftmap.lod;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.util.List;
import java.util.Objects;

public final class LodGenerator {
    private static final int UNEXPLORED_ARGB = 0xFF000000;

    public List<LodLevel> generateStandardLevels(MapTileSnapshot source) {
        Objects.requireNonNull(source, "source");
        SourcePixels pixels = copySourcePixels(source);
        return List.of(
                generate(MapConstants.TILE_SIZE, MapConstants.TILE_SIZE, pixels.argb(), pixels.flags(), 2),
                generate(MapConstants.TILE_SIZE, MapConstants.TILE_SIZE, pixels.argb(), pixels.flags(), 4),
                generate(MapConstants.TILE_SIZE, MapConstants.TILE_SIZE, pixels.argb(), pixels.flags(), 8)
        );
    }

    public LodLevel generate(MapTileSnapshot source, int scale) {
        Objects.requireNonNull(source, "source");
        SourcePixels pixels = copySourcePixels(source);
        return generate(MapConstants.TILE_SIZE, MapConstants.TILE_SIZE, pixels.argb(), pixels.flags(), scale);
    }

    public LodLevel generate(int sourceWidth, int sourceHeight, int[] argb, byte[] flags, int scale) {
        validateInput(sourceWidth, sourceHeight, argb, flags, scale);
        int targetWidth = sourceWidth / scale;
        int targetHeight = sourceHeight / scale;
        int[] result = new int[Math.multiplyExact(targetWidth, targetHeight)];
        byte[] coverage = new byte[result.length];

        for (int targetZ = 0; targetZ < targetHeight; targetZ++) {
            for (int targetX = 0; targetX < targetWidth; targetX++) {
                long red = 0;
                long green = 0;
                long blue = 0;
                int explored = 0;
                int sourceStartX = targetX * scale;
                int sourceStartZ = targetZ * scale;
                for (int offsetZ = 0; offsetZ < scale; offsetZ++) {
                    int sourceRow = (sourceStartZ + offsetZ) * sourceWidth;
                    for (int offsetX = 0; offsetX < scale; offsetX++) {
                        int sourceIndex = sourceRow + sourceStartX + offsetX;
                        if ((flags[sourceIndex] & MapSample.FLAG_EXPLORED) == 0) {
                            continue;
                        }
                        int color = argb[sourceIndex];
                        red += (color >>> 16) & 0xFF;
                        green += (color >>> 8) & 0xFF;
                        blue += color & 0xFF;
                        explored++;
                    }
                }

                int targetIndex = targetZ * targetWidth + targetX;
                if (explored == 0) {
                    result[targetIndex] = UNEXPLORED_ARGB;
                    continue;
                }
                int roundedRed = roundedAverage(red, explored);
                int roundedGreen = roundedAverage(green, explored);
                int roundedBlue = roundedAverage(blue, explored);
                result[targetIndex] = 0xFF000000
                        | (roundedRed << 16)
                        | (roundedGreen << 8)
                        | roundedBlue;
                coverage[targetIndex] = (byte) explored;
            }
        }
        return new LodLevel(scale, targetWidth, targetHeight, result, coverage);
    }

    private static void validateInput(int width, int height, int[] argb, byte[] flags, int scale) {
        if (scale != 2 && scale != 4 && scale != 8) {
            throw new IllegalArgumentException("LOD scale must be 2, 4, or 8");
        }
        if (width <= 0 || height <= 0 || width % scale != 0 || height % scale != 0) {
            throw new IllegalArgumentException("Source dimensions must be positive and divisible by the LOD scale");
        }
        Objects.requireNonNull(argb, "argb");
        Objects.requireNonNull(flags, "flags");
        int pixels = Math.multiplyExact(width, height);
        if (argb.length != pixels || flags.length != pixels) {
            throw new IllegalArgumentException("Source arrays must match the declared dimensions");
        }
    }

    private static int roundedAverage(long sum, int count) {
        return (int) ((sum + count / 2L) / count);
    }

    private static SourcePixels copySourcePixels(MapTileSnapshot source) {
        return new SourcePixels(
                source.argb(),
                source.flags()
        );
    }

    private record SourcePixels(int[] argb, byte[] flags) {
    }
}
