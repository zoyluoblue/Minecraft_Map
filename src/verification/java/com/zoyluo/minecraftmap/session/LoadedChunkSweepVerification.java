package com.zoyluo.minecraftmap.session;

import java.util.HashSet;
import java.util.Set;

/** Deterministic coverage for the bounded center-out reconciliation sweep. */
public final class LoadedChunkSweepVerification {
    private LoadedChunkSweepVerification() {
    }

    public static int verify() {
        MapClientSession.LoadedChunkSweep sweep = new MapClientSession.LoadedChunkSweep(-3, 7, 2);
        Set<Long> seen = new HashSet<>();
        int ordinal = 0;
        while (!sweep.finished()) {
            MapClientSession.LoadedChunkSweep.Coordinate coordinate = sweep.next().orElseThrow();
            if (ordinal++ == 0 && (coordinate.chunkX() != -3 || coordinate.chunkZ() != 7)) {
                throw new AssertionError("Loaded-chunk sweep must begin at the player chunk");
            }
            if (Math.abs(coordinate.chunkX() + 3) > 2 || Math.abs(coordinate.chunkZ() - 7) > 2) {
                throw new AssertionError("Loaded-chunk sweep escaped its bounded radius");
            }
            long packed = (long) coordinate.chunkX() << 32 | coordinate.chunkZ() & 0xFFFFFFFFL;
            if (!seen.add(packed)) {
                throw new AssertionError("Loaded-chunk sweep emitted a duplicate coordinate");
            }
        }
        if (seen.size() != 25 || sweep.next().isPresent()) {
            throw new AssertionError("Radius-two sweep must emit exactly the 5x5 square once");
        }
        return 4;
    }
}
