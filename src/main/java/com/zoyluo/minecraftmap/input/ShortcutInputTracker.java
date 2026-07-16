package com.zoyluo.minecraftmap.input;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Stateful edge detector kept separate from Minecraft classes for deterministic verification. */
public final class ShortcutInputTracker {
    private ShortcutBindings observedBindings;
    private EnumSet<ShortcutAction> previouslyDown = EnumSet.noneOf(ShortcutAction.class);
    private boolean synchronizeNextPoll;

    public Optional<ShortcutAction> poll(
            ShortcutBindings bindings,
            ShortcutKeyState keyState,
            Predicate<ShortcutAction> enabled,
            boolean capturePaused
    ) {
        return pollAll(bindings, keyState, enabled, capturePaused).stream().findFirst();
    }

    public List<ShortcutAction> pollAll(
            ShortcutBindings bindings,
            ShortcutKeyState keyState,
            Predicate<ShortcutAction> enabled,
            boolean capturePaused
    ) {
        Objects.requireNonNull(bindings, "bindings");
        Objects.requireNonNull(keyState, "keyState");
        Objects.requireNonNull(enabled, "enabled");

        Set<ShortcutAction> matching = bindings.matchingActions(keyState);
        EnumSet<ShortcutAction> currentlyDown = EnumSet.noneOf(ShortcutAction.class);
        currentlyDown.addAll(matching);

        boolean bindingsChanged = observedBindings != null && !observedBindings.equals(bindings);
        observedBindings = bindings;
        if (capturePaused || bindingsChanged || synchronizeNextPoll) {
            previouslyDown = currentlyDown;
            synchronizeNextPoll = false;
            return List.of();
        }

        EnumSet<ShortcutAction> pressed = EnumSet.copyOf(currentlyDown);
        pressed.removeAll(previouslyDown);
        previouslyDown = currentlyDown;
        return bindings.resolvePressed(pressed, enabled);
    }

    public void reset() {
        observedBindings = null;
        previouslyDown = EnumSet.noneOf(ShortcutAction.class);
        synchronizeNextPoll = true;
    }
}
