package com.zoyluo.minecraftmap.diagnostics;

import java.util.Map;
import java.util.Objects;

public record SessionErrorSnapshot(
        String latestErrorCode,
        long latestErrorAtEpochMillis,
        Map<SessionErrorCode, Long> counts
) {
    public SessionErrorSnapshot {
        latestErrorCode = Objects.requireNonNull(latestErrorCode, "latestErrorCode");
        Objects.requireNonNull(counts, "counts");
        counts = Map.copyOf(counts);
    }

    public long count(SessionErrorCode code) {
        return counts.getOrDefault(Objects.requireNonNull(code, "code"), 0L);
    }
}
