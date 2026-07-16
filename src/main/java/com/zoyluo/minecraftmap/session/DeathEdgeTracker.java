package com.zoyluo.minecraftmap.session;

/** Detects one alive-to-dead transition without duplicating it while the death screen remains open. */
public final class DeathEdgeTracker {
    private boolean initialized;
    private boolean previouslyDead;

    public void reset(boolean currentlyDead) {
        initialized = true;
        previouslyDead = currentlyDead;
    }

    public boolean update(boolean currentlyDead) {
        if (!initialized) {
            reset(currentlyDead);
            return false;
        }
        boolean died = !previouslyDead && currentlyDead;
        previouslyDead = currentlyDead;
        return died;
    }

    public void clear() {
        initialized = false;
        previouslyDead = false;
    }
}
