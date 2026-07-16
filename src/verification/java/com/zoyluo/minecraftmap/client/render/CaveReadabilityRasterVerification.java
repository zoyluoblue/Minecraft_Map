package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.Arrays;

/** Deterministic checks for the non-persistent cave readability outline. */
public final class CaveReadabilityRasterVerification {
    private CaveReadabilityRasterVerification() {
    }

    public static int verify() {
        expect(CaveReadabilityRaster.appliesTo(new MapLayer(MapLayer.Kind.CAVE, -2)),
                "all cave bands enable the readability outline");
        expect(!CaveReadabilityRaster.appliesTo(MapLayer.surface()),
                "surface rendering remains pixel-for-pixel unchanged");

        Raster isolated = raster(5, 5);
        isolated.source(2, 2, 0xFF808080);
        int isolatedCount = isolated.apply();
        expect(isolatedCount == 8 && isolated.visibleCount() == 9,
                "one source produces exactly one 3-by-3 visible footprint");
        expect(isolated.color(2, 2) == 0xFF808080,
                "the original source color is never overwritten");

        Raster noCascade = raster(7, 7);
        noCascade.source(3, 3, 0xFF909090);
        noCascade.apply();
        expect(noCascade.color(3, 1) == 0xFF000000,
                "generated outline pixels never expand to distance two");

        Raster protectedMask = raster(3, 3);
        protectedMask.source(1, 1, 0xFF709050);
        protectedMask.protect(0, 1, 0x00000000);
        protectedMask.apply();
        expect(protectedMask.color(0, 1) == 0x00000000,
                "missing tiles, borders, and transparent pixels remain protected");

        Raster boundary = raster(3, 2);
        boundary.source(0, 1, 0xFFA0A0A0);
        boundary.protect(1, 0, 0xFF111111);
        boundary.apply();
        expect(boundary.color(2, 0) == 0xFF000000,
                "outline adjacency never wraps across image rows");

        Raster overlap = raster(5, 3);
        overlap.source(1, 1, 0xFF404040);
        overlap.source(3, 1, 0xFFC08040);
        int overlapCount = overlap.apply();
        expect(overlapCount == 13
                        && overlap.color(1, 1) == 0xFF404040
                        && overlap.color(3, 1) == 0xFFC08040,
                "overlapping outlines are deterministic and preserve both sources");
        return 8;
    }

    private static Raster raster(int width, int height) {
        return new Raster(width, height);
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed cave readability scenario: " + scenario);
        }
    }

    private static final class Raster {
        private final int width;
        private final int height;
        private final int[] argb;
        private final byte[] states;

        private Raster(int width, int height) {
            this.width = width;
            this.height = height;
            this.argb = new int[width * height];
            this.states = new byte[width * height];
            Arrays.fill(argb, 0xFF000000);
            Arrays.fill(states, CaveReadabilityRaster.ELIGIBLE);
        }

        private void source(int x, int z, int color) {
            int index = index(x, z);
            argb[index] = color;
            states[index] = CaveReadabilityRaster.SOURCE;
        }

        private void protect(int x, int z, int color) {
            int index = index(x, z);
            argb[index] = color;
            states[index] = CaveReadabilityRaster.PROTECTED;
        }

        private int apply() {
            return CaveReadabilityRaster.apply(argb, states, width, height);
        }

        private int color(int x, int z) {
            return argb[index(x, z)];
        }

        private int visibleCount() {
            return (int) Arrays.stream(argb).filter(color -> color != 0xFF000000).count();
        }

        private int index(int x, int z) {
            return z * width + x;
        }
    }
}
