package com.zoyluo.minecraftmap.client.runtime;

import java.util.OptionalLong;

/** Pure token gate that makes disconnect/retry invalidate every late open-preparation result. */
final class OpenPreparationGate {
    private long nextToken;
    private long activeToken;

    OptionalLong tryBegin() {
        if (activeToken != 0L) {
            return OptionalLong.empty();
        }
        activeToken = nextToken();
        return OptionalLong.of(activeToken);
    }

    boolean complete(long token) {
        if (!isCurrent(token)) {
            return false;
        }
        activeToken = 0L;
        return true;
    }

    void invalidate() {
        activeToken = 0L;
        nextToken();
    }

    boolean active() {
        return activeToken != 0L;
    }

    private boolean isCurrent(long token) {
        return token != 0L && token == activeToken;
    }

    private long nextToken() {
        nextToken = nextToken == Long.MAX_VALUE ? 1L : nextToken + 1L;
        return nextToken;
    }
}
