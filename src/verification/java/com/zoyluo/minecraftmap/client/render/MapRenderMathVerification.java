package com.zoyluo.minecraftmap.client.render;

/** Deterministic checks for map scale, yaw conversion, and rotated-square sampling. */
public final class MapRenderMathVerification {
    private static final double EPSILON = 1.0E-9D;

    private MapRenderMathVerification() {
    }

    public static void verify() {
        verifyWorldMapScaleConsistency();
        verifyWorldMapDiameterLimit();
        verifyLogarithmicZoomSlider();
        verifyMinecraftYawConversion();
        verifySquareRotationOverscan();
        verifyCompactPlayerMarker();
    }

    private static void verifyWorldMapDiameterLimit() {
        for (int[] viewport : new int[][]{
                {1_000, 600},
                {600, 1_000},
                {1_920, 480},
                {320, 240}
        }) {
            double maximum = MapRenderMath.maximumBlocksPerPixelForDiameter(
                    viewport[0],
                    viewport[1],
                    MapRenderMath.MAX_WORLD_MAP_DIAMETER_BLOCKS
            );
            expectClose(
                    Math.max(viewport[0], viewport[1]) * maximum,
                    MapRenderMath.MAX_WORLD_MAP_DIAMETER_BLOCKS,
                    "longest map axis stays at the 10,000-block bound"
            );
            expect(viewport[0] * maximum <= MapRenderMath.MAX_WORLD_MAP_DIAMETER_BLOCKS + EPSILON,
                    "map width stays within the diameter bound");
            expect(viewport[1] * maximum <= MapRenderMath.MAX_WORLD_MAP_DIAMETER_BLOCKS + EPSILON,
                    "map height stays within the diameter bound");
        }
    }

    private static void verifyLogarithmicZoomSlider() {
        double minimum = 0.125D;
        double maximum = 10.0D;
        expectClose(MapRenderMath.zoomSliderPosition(minimum, minimum, maximum), 0.0D,
                "minimum scale is at the top of the zoom rail");
        expectClose(MapRenderMath.zoomSliderPosition(maximum, minimum, maximum), 1.0D,
                "maximum scale is at the bottom of the zoom rail");
        expectClose(MapRenderMath.blocksPerPixelAtZoomSliderPosition(0.0D, minimum, maximum), minimum,
                "top endpoint zooms fully in");
        expectClose(MapRenderMath.blocksPerPixelAtZoomSliderPosition(1.0D, minimum, maximum), maximum,
                "bottom endpoint zooms fully out");
        expectClose(
                MapRenderMath.blocksPerPixelAtZoomSliderPosition(0.5D, minimum, maximum),
                Math.sqrt(minimum * maximum),
                "rail midpoint is the geometric scale midpoint"
        );
        for (double position : new double[]{0.0D, 0.1D, 0.33D, 0.5D, 0.9D, 1.0D}) {
            double scale = MapRenderMath.blocksPerPixelAtZoomSliderPosition(position, minimum, maximum);
            expectClose(MapRenderMath.zoomSliderPosition(scale, minimum, maximum), position,
                    "zoom rail mapping round-trips at " + position);
        }
    }

    private static void verifyWorldMapScaleConsistency() {
        double textureToScreen = MapRenderMath.uniformCoverScale(1024, 640, 512, 320);
        expectClose(textureToScreen, 2.0D, "2x texture projection");
        double logicalBlocksPerPixel = MapRenderMath.clampLogicalBlocksPerPixel(
                32.0D,
                textureToScreen,
                32.0D
        );
        expectClose(logicalBlocksPerPixel, 16.0D, "logical scale is bounded before projection");
        double textureBlocksPerPixel = logicalBlocksPerPixel * textureToScreen;
        expectClose(textureBlocksPerPixel, 32.0D, "texture stays within the bounded tile range");
        expectClose(
                textureBlocksPerPixel / textureToScreen,
                logicalBlocksPerPixel,
                "terrain and overlays retain one screen-space scale"
        );

        double mismatchedAspectScale = MapRenderMath.uniformCoverScale(1000, 601, 512, 308);
        expect(512.0D * mismatchedAspectScale + EPSILON >= 1000.0D,
                "uniform projection covers viewport width");
        expect(308.0D * mismatchedAspectScale + EPSILON >= 601.0D,
                "uniform projection covers viewport height");
    }

    private static void verifyMinecraftYawConversion() {
        for (double yaw : new double[]{0.0D, 90.0D, 180.0D, -90.0D, 37.5D, -142.25D}) {
            double radians = Math.toRadians(yaw);
            MapRenderMath.Point forward = new MapRenderMath.Point(
                    -Math.sin(radians),
                    Math.cos(radians)
            );
            MapRenderMath.Point playerUp = MapRenderMath.rotateScreenOffset(
                    forward.x(),
                    forward.y(),
                    MapRenderMath.playerUpMapRotationDegrees(yaw)
            );
            expectClose(playerUp.x(), 0.0D, "rotated map centers heading X for yaw " + yaw);
            expectClose(playerUp.y(), -1.0D, "rotated map points heading up for yaw " + yaw);

            MapRenderMath.Point fixedArrow = MapRenderMath.rotateScreenOffset(
                    0.0D,
                    -1.0D,
                    MapRenderMath.northFixedArrowRotationDegrees(yaw)
            );
            expectClose(fixedArrow.x(), forward.x(), "fixed-map arrow X for yaw " + yaw);
            expectClose(fixedArrow.y(), forward.y(), "fixed-map arrow Y for yaw " + yaw);
        }

        MapRenderMath.Point northAtSouthHeading = MapRenderMath.rotateScreenOffset(
                0.0D,
                -1.0D,
                MapRenderMath.playerUpMapRotationDegrees(0.0D)
        );
        expectClose(northAtSouthHeading.x(), 0.0D, "north remains centered at south heading");
        expectClose(northAtSouthHeading.y(), 1.0D, "north moves to bottom at south heading");

        MapRenderMath.Point northAtWestHeading = MapRenderMath.rotateScreenOffset(
                0.0D,
                -1.0D,
                MapRenderMath.playerUpMapRotationDegrees(90.0D)
        );
        expectClose(northAtWestHeading.x(), 1.0D, "north moves right at west heading");
        expectClose(northAtWestHeading.y(), 0.0D, "north stays vertically centered at west heading");
    }

    private static void verifySquareRotationOverscan() {
        for (int visibleSize : new int[]{48, 127, 128, 255, 512}) {
            int sampleSize = MapRenderMath.squareOverscanPixels(visibleSize);
            expect(sampleSize >= Math.ceil(visibleSize * Math.sqrt(2.0D)),
                    "overscan contains the 45-degree square at size " + visibleSize);
            expect((sampleSize - visibleSize & 1) == 0,
                    "overscan preserves the visible square's pixel center at size " + visibleSize);
            for (int angle = 0; angle < 360; angle++) {
                expect(MapRenderMath.rotatedSquareExtentFactor(angle)
                                <= (double) sampleSize / visibleSize + EPSILON,
                        "overscan contains square at angle " + angle + " and size " + visibleSize);
            }
        }

        double maximumHudTextureScale = 4.0D
                * MapRenderMath.squareOverscanPixels(512)
                / 128.0D;
        expect(maximumHudTextureScale <= 32.0D,
                "maximum rotated HUD sampling remains within the canvas tile budget");
    }

    private static void verifyCompactPlayerMarker() {
        expect(PlayerMarkerRenderer.outlineWidth() == 5,
                "player marker width stays at the approved compact size");
        expect(PlayerMarkerRenderer.outlineHeight() == 3,
                "player marker height stays at the approved compact size");
    }

    private static void expectClose(double actual, double expected, String message) {
        if (Math.abs(actual - expected) > EPSILON) {
            throw new AssertionError(message + ": expected " + expected + ", got " + actual);
        }
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
