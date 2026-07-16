package com.zoyluo.minecraftmap.client.render;

import java.util.List;

/** Deterministic placement checks for all compact labels below the minimap frame. */
public final class HudCoordinateLayoutVerification {
    private HudCoordinateLayoutVerification() {
    }

    public static int verify() {
        int checks = 0;
        checks += verifyVisibilityAndReserve();
        checks += verifyTopPlacements();
        checks += verifyBottomPlacements();
        checks += verifySmallMarginsAndHorizontalClamp();
        return checks;
    }

    private static int verifyVisibilityAndReserve() {
        check(MapHudRenderer.visibleDetailLineCount(true, true, true, false) == 3,
                "Coordinates, biome and height must produce three ordered public detail lines");
        check(MapHudRenderer.visibleDetailLineCount(true, true, true, true) == 1,
                "Privacy Mode must retain only the hidden-coordinate status line");
        check(MapHudRenderer.visibleDetailLineCount(false, true, true, true) == 0,
                "Privacy Mode must remove biome and height without reserving empty rows");
        check(MapHudRenderer.detailLabelReservedHeight(0, 9) == 0
                        && MapHudRenderer.detailLabelReservedHeight(1, 9) == 7
                        && MapHudRenderer.detailLabelReservedHeight(3, 9) == 19,
                "Half-scale detail reserve must include one map gap and tight inter-line gaps");
        check(MapHudRenderer.detailLabelBottomInset(0, 0) == 0
                        && MapHudRenderer.detailLabelBottomInset(0, 1) == 2
                        && MapHudRenderer.detailLabelBottomInset(8, 3) == 8,
                "Visible detail rows must preserve a safe bottom inset without changing normal margins");
        return 5;
    }

    private static int verifyTopPlacements() {
        int[] mapLefts = {8, 136, 264};
        int[] expectedCenters = {72, 200, 328};
        for (int index = 0; index < mapLefts.length; index++) {
            MapHudRenderer.HudDetailLayout layout = MapHudRenderer.hudDetailLayout(
                    mapLefts[index],
                    8,
                    128,
                    List.of(150, 96, 72),
                    9,
                    400,
                    300
            );
            check(layout.centerX() == expectedCenters[index]
                            && layout.firstTop() == 138
                            && layout.lineTop(0) == 138
                            && layout.lineTop(1) == 144
                            && layout.lineTop(2) == 150,
                    "Top left/center/right details must follow the minimap and start directly below it");
        }
        return mapLefts.length;
    }

    private static int verifyBottomPlacements() {
        int reserve = MapHudRenderer.detailLabelReservedHeight(3, 9);
        int bottomInset = MapHudRenderer.detailLabelBottomInset(8, 3);
        int mapTop = 300 - bottomInset - 128 - reserve;
        int[] mapLefts = {8, 136, 264};
        int[] expectedCenters = {72, 200, 328};
        for (int index = 0; index < mapLefts.length; index++) {
            MapHudRenderer.HudDetailLayout layout = MapHudRenderer.hudDetailLayout(
                    mapLefts[index],
                    mapTop,
                    128,
                    List.of(150, 96, 72),
                    9,
                    400,
                    300
            );
            check(mapTop == 145
                            && layout.centerX() == expectedCenters[index]
                            && layout.firstTop() == 275
                            && layout.lineTop(2) == 287
                            && layout.lineTop(2) + layout.lineHeight() == 292,
                    "Bottom left/center/right minimaps must reserve all detail rows above the bottom margin");
        }
        return mapLefts.length;
    }

    private static int verifySmallMarginsAndHorizontalClamp() {
        int reserve = MapHudRenderer.detailLabelReservedHeight(3, 9);
        int zeroMargin = 0;
        int zeroBottomInset = MapHudRenderer.detailLabelBottomInset(zeroMargin, 3);
        int zeroMarginSize = 240 - zeroMargin - zeroBottomInset - reserve;
        int zeroMarginTop = 240 - zeroBottomInset - zeroMarginSize - reserve;
        MapHudRenderer.HudDetailLayout zeroMarginLayout = MapHudRenderer.hudDetailLayout(
                0, zeroMarginTop, zeroMarginSize, List.of(150, 96, 72), 9, 280, 240
        );
        int onePixelMargin = 1;
        int oneBottomInset = MapHudRenderer.detailLabelBottomInset(onePixelMargin, 3);
        int onePixelMarginSize = 240 - onePixelMargin - oneBottomInset - reserve;
        int onePixelMarginTop = 240 - oneBottomInset - onePixelMarginSize - reserve;
        MapHudRenderer.HudDetailLayout onePixelLayout = MapHudRenderer.hudDetailLayout(
                1, onePixelMarginTop, onePixelMarginSize, List.of(150, 96, 72), 9, 280, 240
        );
        check(zeroMarginSize == 219
                        && onePixelMarginSize == 218
                        && zeroMarginLayout.firstTop() == 221
                        && onePixelLayout.firstTop() == 221
                        && zeroMarginLayout.lineTop(2) + zeroMarginLayout.lineHeight() == 238
                        && onePixelLayout.lineTop(2) + onePixelLayout.lineHeight() == 238,
                "Zero and one-pixel margins must keep the full three-line stack inside the screen");

        MapHudRenderer.HudDetailLayout leftClamped = MapHudRenderer.hudDetailLayout(
                8, 8, 128, List.of(320), 9, 280, 240
        );
        MapHudRenderer.HudDetailLayout centered = MapHudRenderer.hudDetailLayout(
                76, 8, 128, List.of(320), 9, 280, 240
        );
        MapHudRenderer.HudDetailLayout rightClamped = MapHudRenderer.hudDetailLayout(
                144, 8, 128, List.of(320), 9, 280, 240
        );
        check(leftClamped.centerX() == 82
                        && centered.centerX() == 140
                        && rightClamped.centerX() == 198,
                "Long half-scale labels must clamp consistently for left, center and right maps");
        return 2;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
