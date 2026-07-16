package com.zoyluo.minecraftmap.session;

/**
 * Small, thread-safe generation state machine used to invalidate asynchronous work.
 */
public final class SessionLifecycle {
    public enum State {
        CLOSED,
        OPEN
    }

    private long generation;
    private State state = State.CLOSED;

    public synchronized long open() {
        generation = nextGeneration(generation);
        state = State.OPEN;
        return generation;
    }

    public synchronized long invalidateOpenContext() {
        if (state != State.OPEN) {
            throw new IllegalStateException("Cannot invalidate a closed map session");
        }
        generation = nextGeneration(generation);
        return generation;
    }

    /** Returns the generation that the next successful open-context invalidation will publish. */
    public synchronized long nextOpenContextGeneration() {
        if (state != State.OPEN) {
            throw new IllegalStateException("Cannot preview a closed map session");
        }
        return nextGeneration(generation);
    }

    /**
     * Non-throwing compare-and-publish used after an asynchronously prepared context becomes
     * durable. A stale preparation cannot invalidate the currently active runtime.
     */
    public synchronized boolean commitOpenContextGeneration(long expectedGeneration, long preparedGeneration) {
        if (state != State.OPEN
                || generation != expectedGeneration
                || generation == Long.MAX_VALUE
                || preparedGeneration != generation + 1L) {
            return false;
        }
        generation = preparedGeneration;
        return true;
    }

    public synchronized long close() {
        generation = nextGeneration(generation);
        state = State.CLOSED;
        return generation;
    }

    public synchronized long generation() {
        return generation;
    }

    public synchronized State state() {
        return state;
    }

    public synchronized boolean matches(long candidate) {
        return state == State.OPEN && generation == candidate;
    }

    private static long nextGeneration(long current) {
        if (current == Long.MAX_VALUE) {
            throw new IllegalStateException("Map session generation exhausted");
        }
        return current + 1L;
    }
}
