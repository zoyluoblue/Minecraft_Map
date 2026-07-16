package com.zoyluo.minecraftmap.session;

/**
 * Pure hysteresis state for Overworld automatic cave presentation.
 *
 * <p>The Minecraft-facing caller samples a bounded 3x3 roof probe every five ticks. Keeping
 * the timing and coverage decision here makes the transition rules deterministic and leaves
 * all world access on the client thread.</p>
 */
public final class AutomaticCaveDetector {
    public static final int SAMPLE_INTERVAL_TICKS = 5;
    public static final int ROOF_COLUMNS = 9;
    public static final int REQUIRED_COVERED_COLUMNS = 5;
    public static final int ENTER_CONFIRMATION_SAMPLES = 4;
    public static final int EXIT_CONFIRMATION_SAMPLES = 12;

    public enum Observation {
        COVERED,
        OPEN,
        UNAVAILABLE
    }

    private boolean caveActive;
    private int contrarySamples;

    public boolean caveActive() {
        return caveActive;
    }

    /**
     * Applies one sampled observation and returns whether the published cave state changed.
     * Unavailable observations neither enter nor exit cave mode, avoiding false transitions at
     * a temporarily missing client-chunk boundary.
     */
    public boolean observe(Observation observation) {
        if (observation == null) {
            throw new NullPointerException("observation");
        }
        if (observation == Observation.UNAVAILABLE) {
            return false;
        }

        boolean targetCaveState = observation == Observation.COVERED;
        if (targetCaveState == caveActive) {
            contrarySamples = 0;
            return false;
        }

        contrarySamples++;
        int requiredSamples = caveActive
                ? EXIT_CONFIRMATION_SAMPLES
                : ENTER_CONFIRMATION_SAMPLES;
        if (contrarySamples < requiredSamples) {
            return false;
        }
        caveActive = targetCaveState;
        contrarySamples = 0;
        return true;
    }

    public void reset() {
        caveActive = false;
        contrarySamples = 0;
    }

    /** Center-plus-majority coverage rejects open ravines and one-column trunks. */
    public static Observation classifyCoverage(int coveredColumns, boolean centerCovered) {
        if (coveredColumns < 0 || coveredColumns > ROOF_COLUMNS) {
            throw new IllegalArgumentException("coveredColumns must be within 0..9");
        }
        return centerCovered && coveredColumns >= REQUIRED_COVERED_COLUMNS
                ? Observation.COVERED
                : Observation.OPEN;
    }
}
