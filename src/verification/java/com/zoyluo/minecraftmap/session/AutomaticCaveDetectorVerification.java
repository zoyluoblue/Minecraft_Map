package com.zoyluo.minecraftmap.session;

/** Deterministic checks for coverage classification and cave-mode hysteresis. */
public final class AutomaticCaveDetectorVerification {
    private AutomaticCaveDetectorVerification() {
    }

    public static int verify() {
        expect(
                AutomaticCaveDetector.SAMPLE_INTERVAL_TICKS
                        * AutomaticCaveDetector.ENTER_CONFIRMATION_SAMPLES == 20,
                "entry confirmation is approximately one second"
        );
        expect(
                AutomaticCaveDetector.SAMPLE_INTERVAL_TICKS
                        * AutomaticCaveDetector.EXIT_CONFIRMATION_SAMPLES == 60,
                "exit confirmation is approximately three seconds"
        );
        expect(
                AutomaticCaveDetector.classifyCoverage(1, true)
                        == AutomaticCaveDetector.Observation.OPEN,
                "one trunk column cannot trigger cave mode"
        );
        expect(
                AutomaticCaveDetector.classifyCoverage(4, true)
                        == AutomaticCaveDetector.Observation.OPEN,
                "minority roof coverage remains open"
        );
        expect(
                AutomaticCaveDetector.classifyCoverage(5, true)
                        == AutomaticCaveDetector.Observation.COVERED,
                "majority roof coverage is covered"
        );
        expect(
                AutomaticCaveDetector.classifyCoverage(8, false)
                        == AutomaticCaveDetector.Observation.OPEN,
                "an open center rejects a narrow open ravine"
        );

        AutomaticCaveDetector detector = new AutomaticCaveDetector();
        for (int index = 1; index < AutomaticCaveDetector.ENTER_CONFIRMATION_SAMPLES; index++) {
            expect(!detector.observe(AutomaticCaveDetector.Observation.COVERED),
                    "entry waits for the full confirmation window");
        }
        expect(!detector.caveActive(), "entry is not published early");
        expect(detector.observe(AutomaticCaveDetector.Observation.COVERED),
                "sustained cover enters cave mode");
        expect(detector.caveActive(), "entry publishes cave state");

        expect(!detector.observe(AutomaticCaveDetector.Observation.OPEN),
                "one open sample cannot exit cave mode");
        expect(!detector.observe(AutomaticCaveDetector.Observation.UNAVAILABLE),
                "unavailable coverage does not force an exit");
        for (int index = 1; index < AutomaticCaveDetector.EXIT_CONFIRMATION_SAMPLES - 1; index++) {
            expect(!detector.observe(AutomaticCaveDetector.Observation.OPEN),
                    "exit waits for the full confirmation window");
        }
        expect(detector.observe(AutomaticCaveDetector.Observation.OPEN),
                "sustained open sky exits cave mode");
        expect(!detector.caveActive(), "exit publishes surface state");

        for (int index = 0; index < AutomaticCaveDetector.ENTER_CONFIRMATION_SAMPLES - 1; index++) {
            detector.observe(AutomaticCaveDetector.Observation.COVERED);
        }
        detector.observe(AutomaticCaveDetector.Observation.OPEN);
        expect(!detector.observe(AutomaticCaveDetector.Observation.COVERED),
                "opposite evidence resets a partial entry streak");
        detector.reset();
        expect(!detector.caveActive(), "reset returns to the safe surface state");
        return 14;
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed scenario: " + scenario);
        }
    }
}
