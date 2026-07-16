package com.zoyluo.minecraftmap.diagnostics;

import java.time.Clock;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded counters only; exception messages and paths are deliberately not retained. */
public final class SessionDiagnostics {
    private record Latest(SessionErrorCode code, long atEpochMillis) {
    }

    private final Clock clock;
    private final Map<SessionErrorCode, AtomicLong> counts = new EnumMap<>(SessionErrorCode.class);
    private final AtomicReference<Latest> latest = new AtomicReference<>(new Latest(SessionErrorCode.NONE, 0L));

    public SessionDiagnostics() {
        this(Clock.systemUTC());
    }

    SessionDiagnostics(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        for (SessionErrorCode code : SessionErrorCode.values()) {
            counts.put(code, new AtomicLong());
        }
    }

    public void record(SessionErrorCode code) {
        Objects.requireNonNull(code, "code");
        if (code == SessionErrorCode.NONE) {
            return;
        }
        counts.get(code).incrementAndGet();
        latest.set(new Latest(code, clock.millis()));
    }

    public SessionErrorSnapshot snapshot() {
        EnumMap<SessionErrorCode, Long> values = new EnumMap<>(SessionErrorCode.class);
        counts.forEach((code, count) -> {
            long value = count.get();
            if (value != 0L) {
                values.put(code, value);
            }
        });
        Latest current = latest.get();
        return new SessionErrorSnapshot(current.code().stableCode(), current.atEpochMillis(), values);
    }

    public String latestErrorCode() {
        return latest.get().code().stableCode();
    }
}
