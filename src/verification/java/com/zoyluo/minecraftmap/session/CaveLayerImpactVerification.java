package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.List;

/** Deterministic checks for block-change invalidation across projected cave capture bands. */
public final class CaveLayerImpactVerification {
    private CaveLayerImpactVerification() {
    }

    public static int verify() {
        expect(containsLayer(10, 1),
                "a projected floor change in band 0 refreshes active cave layer 1");
        expect(containsLayer(15, 1),
                "a projected boundary change in band 0 refreshes active cave layer 1");
        expect(containsLayer(32, 1),
                "a roof change at the start of band 2 refreshes active cave layer 1");
        expect(containsLayer(40, 1),
                "a roof change inside band 2 refreshes active cave layer 1");
        expect(!containsLayer(48, 1),
                "an unrelated change in band 3 does not refresh cave layer 1");

        List<MapLayer> negative = CaveLayerImpact.affectedByBlockChange(-1);
        expect(indices(negative).equals(List.of(-2, -1, 0)),
                "negative block heights retain floor-divided adjacent bands");

        List<MapLayer> ordinary = CaveLayerImpact.affectedByBlockChange(16);
        expect(indices(ordinary).equals(List.of(0, 1, 2)),
                "each block change produces exactly the lower, current, and upper target bands");
        return 7;
    }

    private static boolean containsLayer(int blockY, int targetIndex) {
        return CaveLayerImpact.affectedByBlockChange(blockY).stream()
                .anyMatch(layer -> layer.index() == targetIndex);
    }

    private static List<Integer> indices(List<MapLayer> layers) {
        return layers.stream().map(MapLayer::index).toList();
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed cave layer impact scenario: " + scenario);
        }
    }
}
