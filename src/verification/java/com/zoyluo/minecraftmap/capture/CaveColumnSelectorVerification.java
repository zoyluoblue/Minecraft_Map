package com.zoyluo.minecraftmap.capture;

import java.util.Set;

/** Deterministic checks for readable, bounded cave-floor projection. */
public final class CaveColumnSelectorVerification {
    private CaveColumnSelectorVerification() {
    }

    public static int verify() {
        CaveColumnSelector.Result inBand = select(Set.of(18), Set.of(18));
        expect(inBand != null && inBand.floorY() == 18,
                "an ordinary floor inside the active band remains visible");

        CaveColumnSelector.Result tallCavern = select(Set.of(10), Set.of(10));
        expect(tallCavern != null && tallCavern.floorY() == 10,
                "a tall cavern floor one band below projects into an open active band");

        CaveColumnSelector.Result boundaryFloor = select(Set.of(15), Set.of(15));
        expect(boundaryFloor != null && boundaryFloor.floorY() == 15,
                "the floor immediately below a band boundary remains visible");

        CaveColumnSelector.Result sealedBelow = select(
                Set.of(10, 14, 15),
                Set.of(10, 14, 15)
        );
        expect(sealedBelow != null && sealedBelow.floorY() == 15,
                "a sealed cave below exposes its cap instead of leaking the lower floor");

        CaveColumnSelector.Result blockedEntry = select(Set.of(10, 16), Set.of(10, 16));
        expect(blockedEntry != null && blockedEntry.floorY() == 16,
                "an in-band boundary floor remains authoritative over lower projection");

        CaveColumnSelector.Result tooDeep = select(Set.of(-1), Set.of(-1));
        expect(tooDeep == null,
                "projection never scans more than one extra 16-block band");

        CaveColumnSelector.Result roofed = select(
                Set.of(18, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33),
                Set.of(18, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33)
        );
        expect(roofed != null && roofed.floorY() == 18 && roofed.blockingAboveWithinBand(),
                "blocking geometry above a selected floor retains roof shading metadata");

        CaveColumnSelector.Result worldBottom = CaveColumnSelector.select(
                0,
                15,
                -5,
                319,
                new TestColumn(Set.of(-5), Set.of(-5))
        );
        expect(worldBottom != null && worldBottom.floorY() == -5,
                "lower projection clamps safely to the world bottom");
        return 8;
    }

    private static CaveColumnSelector.Result select(Set<Integer> usable, Set<Integer> blocking) {
        return CaveColumnSelector.select(
                16,
                31,
                -64,
                319,
                new TestColumn(usable, blocking)
        );
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed cave projection scenario: " + scenario);
        }
    }

    private record TestColumn(
            Set<Integer> usable,
            Set<Integer> blocking
    ) implements CaveColumnSelector.ColumnAccess {
        @Override
        public boolean isUsableSurface(int blockY) {
            return usable.contains(blockY);
        }

        @Override
        public boolean isBlocking(int blockY) {
            return blocking.contains(blockY);
        }
    }
}
