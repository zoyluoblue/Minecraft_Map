package com.zoyluo.minecraftmap.input;

/** Read-only keyboard snapshot used by shortcut matching and pure verification. */
@FunctionalInterface
public interface ShortcutKeyState {
    boolean isPressed(String keyId);
}
