package com.zoyluo.minecraftmap.input;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Immutable, complete and conflict-checked binding set for all map shortcut actions. */
public final class ShortcutBindings {
    public static final String KEY_B = "key.keyboard.b";
    public static final String KEY_M = "key.keyboard.m";
    public static final String KEY_UP = "key.keyboard.up";
    public static final String KEY_DOWN = "key.keyboard.down";
    public static final String KEY_LEFT = "key.keyboard.left";
    public static final String KEY_RIGHT = "key.keyboard.right";

    private static final Comparator<ShortcutAction> RESOLUTION_ORDER = Comparator
            .<ShortcutAction>comparingInt(ShortcutAction::resolutionPriority);
    private static final ShortcutBindings DEFAULTS = createDefaults();

    private final Map<ShortcutAction, ShortcutBinding> bindings;

    public ShortcutBindings(Map<ShortcutAction, ShortcutBinding> bindings) {
        Objects.requireNonNull(bindings, "bindings");
        EnumMap<ShortcutAction, ShortcutBinding> copy = new EnumMap<>(ShortcutAction.class);
        for (ShortcutAction action : ShortcutAction.values()) {
            ShortcutBinding binding = bindings.get(action);
            if (binding == null) {
                throw new IllegalArgumentException(
                        "Missing shortcut binding for " + action.serializedName()
                );
            }
            copy.put(action, binding);
        }
        if (bindings.size() != ShortcutAction.values().length) {
            throw new IllegalArgumentException("Shortcut bindings contain unsupported actions");
        }
        validateNoExactDuplicates(copy);
        this.bindings = Collections.unmodifiableMap(copy);
    }

    public static ShortcutBindings defaults() {
        return DEFAULTS;
    }

    public ShortcutBinding binding(ShortcutAction action) {
        return bindings.get(Objects.requireNonNull(action, "action"));
    }

    public Map<ShortcutAction, ShortcutBinding> asMap() {
        return bindings;
    }

    public ShortcutBindings withBinding(ShortcutAction action, ShortcutBinding binding) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(binding, "binding");
        EnumMap<ShortcutAction, ShortcutBinding> updated = new EnumMap<>(bindings);
        updated.put(action, binding);
        return new ShortcutBindings(updated);
    }

    /** Returns the other action that already owns an exact chord, if any. */
    public Optional<ShortcutAction> exactDuplicateFor(ShortcutAction action, ShortcutBinding candidate) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(candidate, "candidate");
        for (ShortcutAction other : ShortcutAction.values()) {
            if (other != action && candidate.equals(bindings.get(other))) {
                return Optional.of(other);
            }
        }
        return Optional.empty();
    }

    public Set<ShortcutAction> matchingActions(ShortcutKeyState keyState) {
        Objects.requireNonNull(keyState, "keyState");
        EnumSet<ShortcutAction> matches = EnumSet.noneOf(ShortcutAction.class);
        for (ShortcutAction action : ShortcutAction.values()) {
            if (binding(action).matches(keyState)) {
                matches.add(action);
            }
        }
        return Collections.unmodifiableSet(matches);
    }

    public Optional<ShortcutAction> resolveMostSpecific(
            Set<ShortcutAction> candidates,
            Predicate<ShortcutAction> enabled
    ) {
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(enabled, "enabled");
        return candidates.stream()
                .filter(enabled)
                .sorted(Comparator
                        .<ShortcutAction>comparingInt(action -> binding(action).specificity())
                        .reversed()
                        .thenComparing(RESOLUTION_ORDER))
                .findFirst();
    }

    /** Resolves at most one action per primary key while retaining independent simultaneous keys. */
    public List<ShortcutAction> resolvePressed(
            Set<ShortcutAction> candidates,
            Predicate<ShortcutAction> enabled
    ) {
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(enabled, "enabled");
        Map<String, EnumSet<ShortcutAction>> byPrimaryKey = new LinkedHashMap<>();
        for (ShortcutAction action : ShortcutAction.values()) {
            if (candidates.contains(action)) {
                byPrimaryKey.computeIfAbsent(
                        binding(action).primaryKeyId(),
                        ignored -> EnumSet.noneOf(ShortcutAction.class)
                ).add(action);
            }
        }
        List<ShortcutAction> resolved = new ArrayList<>(byPrimaryKey.size());
        byPrimaryKey.values().forEach(group -> resolveMostSpecific(group, enabled).ifPresent(resolved::add));
        resolved.sort(RESOLUTION_ORDER);
        return List.copyOf(resolved);
    }

    private static ShortcutBindings createDefaults() {
        EnumMap<ShortcutAction, ShortcutBinding> defaults = new EnumMap<>(ShortcutAction.class);
        defaults.put(ShortcutAction.OPEN_WORLD_MAP, ShortcutBinding.key(KEY_M));
        defaults.put(ShortcutAction.OPEN_SETTINGS, ShortcutBinding.chord(KEY_M, ShortcutBinding.LEFT_ALT));
        defaults.put(ShortcutAction.OPEN_COORDINATE_MANAGER, ShortcutBinding.key(KEY_B));
        defaults.put(ShortcutAction.MINIMAP_ZOOM_IN, ShortcutBinding.key(KEY_UP));
        defaults.put(ShortcutAction.MINIMAP_ZOOM_OUT, ShortcutBinding.key(KEY_DOWN));
        defaults.put(ShortcutAction.MINIMAP_FRAME_GROW, ShortcutBinding.key(KEY_LEFT));
        defaults.put(ShortcutAction.MINIMAP_FRAME_SHRINK, ShortcutBinding.key(KEY_RIGHT));
        return new ShortcutBindings(defaults);
    }

    private static void validateNoExactDuplicates(Map<ShortcutAction, ShortcutBinding> bindings) {
        ShortcutAction[] actions = ShortcutAction.values();
        for (int left = 0; left < actions.length; left++) {
            for (int right = left + 1; right < actions.length; right++) {
                if (bindings.get(actions[left]).equals(bindings.get(actions[right]))) {
                    throw new IllegalArgumentException(
                            "Exact shortcut duplicate: " + actions[left].serializedName()
                                    + " and " + actions[right].serializedName()
                    );
                }
            }
        }
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof ShortcutBindings that && bindings.equals(that.bindings);
    }

    @Override
    public int hashCode() {
        return bindings.hashCode();
    }

    @Override
    public String toString() {
        return "ShortcutBindings" + bindings;
    }
}
