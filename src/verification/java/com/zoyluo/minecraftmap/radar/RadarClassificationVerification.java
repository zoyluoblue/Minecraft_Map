package com.zoyluo.minecraftmap.radar;

/** Deterministic checks for the signal precedence used by the live entity classifier. */
public final class RadarClassificationVerification {
    private RadarClassificationVerification() {
    }

    public static void verify() {
        expect(classify(true, false, false, false, false, false, true) == RadarCategory.PLAYER,
                "players are blue regardless of spawn group");
        expect(classify(false, true, false, true, true, true, true) == RadarCategory.NEUTRAL,
                "calm angerable mobs are neutral");
        expect(classify(false, true, true, false, true, true, true) == RadarCategory.HOSTILE,
                "angerable mobs targeting the local player are hostile");
        expect(classify(false, false, false, true, false, false, false) == RadarCategory.HOSTILE,
                "hostile mobs are red");
        expect(classify(false, false, false, false, true, true, true) == RadarCategory.FRIENDLY,
                "animals are green");
        expect(classify(false, false, false, false, false, true, true) == RadarCategory.NEUTRAL,
                "other passive living entities are neutral");
        expect(classify(false, false, false, false, false, false, false) == RadarCategory.UNKNOWN,
                "unclassified living entities remain gray");
        RadarFilterVerification.verify();
    }

    private static RadarCategory classify(
            boolean player,
            boolean angerable,
            boolean angryAtSelfOrUniversal,
            boolean hostile,
            boolean animal,
            boolean passive,
            boolean peaceful
    ) {
        return RadarTracker.classifySignals(
                player,
                angerable,
                angryAtSelfOrUniversal,
                hostile,
                animal,
                passive,
                peaceful
        );
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
