package com.zoyluo.minecraftmap.client.render;

import java.util.HashSet;
import java.util.Set;

/** Deterministic checks for waypoint glyph bounds, fallback behavior, and edge projection. */
public final class WaypointMarkerRendererVerification {
    private static final double EPSILON = 1.0E-9D;

    private WaypointMarkerRendererVerification() {
    }

    public static int verify() {
        int checks = 0;
        String[] iconIds = {
                "minecraft_map:marker",
                "minecraft_map:home",
                "minecraft_map:portal",
                "minecraft_map:chest",
                "minecraft_map:danger",
                "minecraft_map:death"
        };
        Set<Long> signatures = new HashSet<>();
        for (String iconId : iconIds) {
            WaypointMarkerRenderer.GlyphBounds bounds = WaypointMarkerRenderer.glyphBounds(iconId, false);
            expect(bounds.minimumX() >= -3 && bounds.maximumX() <= 3,
                    iconId + " stays inside the 7-pixel horizontal budget");
            expect(bounds.minimumY() >= -3 && bounds.maximumY() <= 3,
                    iconId + " stays inside the 7-pixel vertical budget");
            expect(bounds.minimumX() <= bounds.maximumX() && bounds.minimumY() <= bounds.maximumY(),
                    iconId + " has visible pixels");
            expect(signatures.add(WaypointMarkerRenderer.glyphSignature(iconId, false)),
                    iconId + " has a distinct pixel silhouette");
            checks += 4;
        }

        expect(WaypointMarkerRenderer.resolvedKind("future_mod:unknown", false)
                        == WaypointMarkerRenderer.GlyphKind.MARKER,
                "unknown icon IDs fall back to marker");
        expect(WaypointMarkerRenderer.glyphSignature("future_mod:unknown", false)
                        == WaypointMarkerRenderer.glyphSignature("minecraft_map:marker", false),
                "unknown icon fallback uses the marker pixels");
        expect(WaypointMarkerRenderer.resolvedKind("minecraft_map:home", true)
                        == WaypointMarkerRenderer.GlyphKind.DEATH,
                "death points override a stored non-death icon");
        HudMarker deathMarker = new HudMarker(1.0D, 2.0D, 0xFFEB5757, "minecraft_map:home", true);
        expect(deathMarker.iconId().equals(WaypointMarkerRenderer.DEATH_ICON_ID),
                "HUD data normalizes death points to the death icon");
        checks += 4;

        int left = 11;
        int top = 17;
        int size = 128;
        double[][] directions = {
                {0.0D, -1.0D},
                {1.0D, -1.0D},
                {1.0D, 0.0D},
                {2.0D, 1.0D},
                {0.0D, 1.0D},
                {-1.0D, 1.0D},
                {-1.0D, 0.0D},
                {-3.0D, -2.0D}
        };
        for (boolean circle : new boolean[]{false, true}) {
            for (double[] direction : directions) {
                WaypointMarkerRenderer.EdgeProjection projection = WaypointMarkerRenderer.projectToEdge(
                        left, top, size, circle, direction[0], direction[1]
                );
                double magnitude = Math.hypot(direction[0], direction[1]);
                double expectedX = direction[0] / magnitude;
                double expectedY = direction[1] / magnitude;
                expectClose(projection.directionX(), expectedX,
                        "edge projection preserves horizontal direction");
                expectClose(projection.directionY(), expectedY,
                        "edge projection preserves vertical direction");
                expect(projection.centerX() - 3 >= left && projection.centerX() + 3 < left + size,
                        "edge triangle stays inside horizontal scissor bounds");
                expect(projection.centerY() - 3 >= top && projection.centerY() + 3 < top + size,
                        "edge triangle stays inside vertical scissor bounds");
                MapRenderMath.Point rotatedTip = MapRenderMath.rotateScreenOffset(
                        0.0D,
                        -1.0D,
                        projection.clockwiseDegrees()
                );
                expectClose(rotatedTip.x(), expectedX, "edge triangle points toward target X");
                expectClose(rotatedTip.y(), expectedY, "edge triangle points toward target Y");
                double projectedX = projection.centerX() - (left + size / 2);
                double projectedY = projection.centerY() - (top + size / 2);
                if (circle) {
                    expect(Math.abs(Math.hypot(projectedX, projectedY) - 59.0D) <= 1.0D,
                            "circle projection reaches the safe radial boundary");
                } else {
                    expect(Math.abs(Math.max(Math.abs(projectedX), Math.abs(projectedY)) - 59.0D) <= 1.0D,
                            "square projection reaches the safe axis boundary");
                }
                checks += 7;
            }
        }

        expectThrows(() -> WaypointMarkerRenderer.projectToEdge(left, top, size, false, 0.0D, 0.0D),
                "zero direction is rejected");
        expectThrows(() -> WaypointMarkerRenderer.projectToEdge(left, top, size, false, Double.NaN, 1.0D),
                "non-finite direction is rejected");
        expectThrows(() -> WaypointMarkerRenderer.projectToEdge(left, top, 10, false, 1.0D, 0.0D),
                "undersized map projection is rejected");
        return checks + 3;
    }

    private static void expectThrows(Runnable operation, String message) {
        try {
            operation.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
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
