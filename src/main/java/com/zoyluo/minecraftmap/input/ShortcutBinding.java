package com.zoyluo.minecraftmap.input;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One keyboard key with zero or more physical modifier keys. */
public record ShortcutBinding(String primaryKeyId, List<String> modifierKeyIds) {
    public static final String LEFT_SHIFT = "key.keyboard.left.shift";
    public static final String LEFT_CONTROL = "key.keyboard.left.control";
    public static final String LEFT_ALT = "key.keyboard.left.alt";
    public static final String LEFT_SUPER = "key.keyboard.left.win";
    public static final String RIGHT_SHIFT = "key.keyboard.right.shift";
    public static final String RIGHT_CONTROL = "key.keyboard.right.control";
    public static final String RIGHT_ALT = "key.keyboard.right.alt";
    public static final String RIGHT_SUPER = "key.keyboard.right.win";

    private static final Set<String> MODIFIER_KEYS = Set.of(
            LEFT_CONTROL, RIGHT_CONTROL,
            LEFT_ALT, RIGHT_ALT,
            LEFT_SHIFT, RIGHT_SHIFT,
            LEFT_SUPER, RIGHT_SUPER
    );
    private static final Map<String, Integer> MODIFIER_ORDER = Map.of(
            LEFT_CONTROL, 0,
            RIGHT_CONTROL, 1,
            LEFT_ALT, 2,
            RIGHT_ALT, 3,
            LEFT_SHIFT, 4,
            RIGHT_SHIFT, 5,
            LEFT_SUPER, 6,
            RIGHT_SUPER, 7
    );
    private static final Comparator<String> MODIFIER_COMPARATOR = Comparator
            .comparingInt((String key) -> MODIFIER_ORDER.getOrDefault(key, Integer.MAX_VALUE))
            .thenComparing(Comparator.naturalOrder());

    public ShortcutBinding {
        primaryKeyId = requireKeyboardKey(primaryKeyId, "primaryKeyId");
        if (isModifierKey(primaryKeyId)) {
            throw new IllegalArgumentException("A shortcut requires a non-modifier primary key");
        }
        Objects.requireNonNull(modifierKeyIds, "modifierKeyIds");
        if (modifierKeyIds.size() > MODIFIER_KEYS.size()) {
            throw new IllegalArgumentException("Too many shortcut modifiers");
        }
        Set<String> unique = new HashSet<>();
        List<String> canonical = new ArrayList<>(modifierKeyIds.size());
        for (String modifier : modifierKeyIds) {
            String key = requireKeyboardKey(modifier, "modifierKeyId");
            if (!MODIFIER_KEYS.contains(key)) {
                throw new IllegalArgumentException("Shortcut modifier is not supported: " + key);
            }
            if (!unique.add(key)) {
                throw new IllegalArgumentException("Shortcut modifier is duplicated: " + key);
            }
            canonical.add(key);
        }
        canonical.sort(MODIFIER_COMPARATOR);
        modifierKeyIds = List.copyOf(canonical);
    }

    public static ShortcutBinding key(String primaryKeyId) {
        return new ShortcutBinding(primaryKeyId, List.of());
    }

    public static ShortcutBinding chord(String primaryKeyId, String... modifierKeyIds) {
        Objects.requireNonNull(modifierKeyIds, "modifierKeyIds");
        return new ShortcutBinding(primaryKeyId, Arrays.asList(modifierKeyIds));
    }

    public int specificity() {
        return modifierKeyIds.size();
    }

    /**
     * Matches required keys without rejecting additional modifiers. Resolution therefore lets a
     * more specific chord such as Alt+M take precedence over its plain-M prefix.
     */
    public boolean matches(ShortcutKeyState keyState) {
        Objects.requireNonNull(keyState, "keyState");
        if (!keyState.isPressed(primaryKeyId)) {
            return false;
        }
        for (String modifier : modifierKeyIds) {
            if (!keyState.isPressed(modifier)) {
                return false;
            }
        }
        return true;
    }

    public boolean isStrictlyMoreSpecificThan(ShortcutBinding other) {
        Objects.requireNonNull(other, "other");
        return primaryKeyId.equals(other.primaryKeyId)
                && modifierKeyIds.size() > other.modifierKeyIds.size()
                && modifierKeyIds.containsAll(other.modifierKeyIds);
    }

    public static boolean isModifierKey(String keyId) {
        return MODIFIER_KEYS.contains(keyId);
    }

    private static String requireKeyboardKey(String keyId, String field) {
        Objects.requireNonNull(keyId, field);
        if (keyId.isBlank() || keyId.length() > 128 || !keyId.startsWith("key.keyboard.")) {
            throw new IllegalArgumentException(field + " is not a stable keyboard key ID");
        }
        for (int index = 0; index < keyId.length(); index++) {
            char character = keyId.charAt(index);
            if (!(character >= 'a' && character <= 'z')
                    && !(character >= '0' && character <= '9')
                    && character != '.' && character != '_' && character != '-') {
                throw new IllegalArgumentException(field + " is not a stable keyboard key ID");
            }
        }
        if ("key.keyboard.unknown".equals(keyId)) {
            throw new IllegalArgumentException(field + " cannot be the unknown key");
        }
        return keyId;
    }
}
