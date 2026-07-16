package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.config.PerformancePreset;

import java.util.Objects;

/** Fixed client-thread work budgets. Presets may reduce work but never remove the hard queue limits. */
public record SessionWorkBudget(int chunkSnapshotsPerTick, int radarRefreshTicks) {
    public SessionWorkBudget {
        if (chunkSnapshotsPerTick < 1 || chunkSnapshotsPerTick > 8) {
            throw new IllegalArgumentException("chunkSnapshotsPerTick must be within 1..8");
        }
        if (radarRefreshTicks < 1 || radarRefreshTicks > 20) {
            throw new IllegalArgumentException("radarRefreshTicks must be within 1..20");
        }
    }

    public static SessionWorkBudget forPreset(PerformancePreset preset) {
        return switch (Objects.requireNonNull(preset, "preset")) {
            case POWER_SAVING -> new SessionWorkBudget(1, 4);
            case BALANCED -> new SessionWorkBudget(2, 2);
            case HIGH_RESPONSE -> new SessionWorkBudget(4, 1);
        };
    }

    public boolean refreshRadarOn(long tick) {
        return Math.floorMod(tick, radarRefreshTicks) == 0;
    }

    public int chunkSnapshotsOn(long tick, boolean presentationActive) {
        return presentationActive
                ? chunkSnapshotsPerTick
                : Math.floorMod(tick, 20L) == 0L ? 1 : 0;
    }

    public boolean refreshRadarOn(long tick, boolean presentationActive) {
        return presentationActive ? refreshRadarOn(tick) : Math.floorMod(tick, 20L) == 0L;
    }
}
