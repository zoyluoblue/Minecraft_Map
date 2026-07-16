package com.zoyluo.minecraftmap.input;

import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Dependency-free verification for shortcut validation, precedence and input edges. */
public final class ShortcutBindingsVerification {
    private static int checks;

    private ShortcutBindingsVerification() {
    }

    public static void main(String[] arguments) {
        System.out.println("Shortcut binding verification passed: " + verify() + " checks");
    }

    public static int verify() {
        checks = 0;
        verifyDefaults();
        verifyCanonicalChords();
        verifyExactDuplicateValidation();
        verifySpecificityResolution();
        verifySinglePressEdges();
        verifyCapturePause();
        verifyBindingReplacementSynchronization();
        verifyStableActionIds();
        return checks;
    }

    private static void verifyDefaults() {
        ShortcutBindings defaults = ShortcutBindings.defaults();
        check(defaults.asMap().size() == ShortcutAction.values().length,
                "Every shortcut action must have a default binding");
        check(defaults.binding(ShortcutAction.OPEN_WORLD_MAP)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_M)),
                "M must remain the default world-map shortcut");
        check(defaults.binding(ShortcutAction.OPEN_SETTINGS)
                        .equals(ShortcutBinding.chord(ShortcutBindings.KEY_M, ShortcutBinding.LEFT_ALT)),
                "Left Alt/Option + M must remain the default settings shortcut");
        check(defaults.binding(ShortcutAction.OPEN_COORDINATE_MANAGER)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_B)),
                "B must remain the default coordinate-manager shortcut");
        check(defaults.binding(ShortcutAction.MINIMAP_ZOOM_IN)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_UP))
                        && defaults.binding(ShortcutAction.MINIMAP_ZOOM_OUT)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_DOWN)),
                "Up and Down must remain the default minimap zoom shortcuts");
        check(defaults.binding(ShortcutAction.MINIMAP_FRAME_GROW)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_LEFT))
                        && defaults.binding(ShortcutAction.MINIMAP_FRAME_SHRINK)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_RIGHT)),
                "Left and Right must remain the default minimap frame shortcuts");
    }

    private static void verifyCanonicalChords() {
        ShortcutBinding first = ShortcutBinding.chord(
                "key.keyboard.k",
                ShortcutBinding.RIGHT_SHIFT,
                ShortcutBinding.LEFT_CONTROL,
                ShortcutBinding.LEFT_ALT
        );
        ShortcutBinding second = ShortcutBinding.chord(
                "key.keyboard.k",
                ShortcutBinding.LEFT_ALT,
                ShortcutBinding.RIGHT_SHIFT,
                ShortcutBinding.LEFT_CONTROL
        );
        check(first.equals(second), "Modifier order must not change chord identity");
        check(first.modifierKeyIds().equals(List.of(
                        ShortcutBinding.LEFT_CONTROL,
                        ShortcutBinding.LEFT_ALT,
                        ShortcutBinding.RIGHT_SHIFT
                )),
                "Modifiers must use a deterministic persisted order");
        expectFailure(() -> ShortcutBinding.key(ShortcutBinding.LEFT_ALT),
                "A modifier-only shortcut must be rejected");
        expectFailure(() -> ShortcutBinding.chord(
                        "key.keyboard.k", ShortcutBinding.LEFT_ALT, ShortcutBinding.LEFT_ALT),
                "Repeated modifiers must be rejected");
        expectFailure(() -> ShortcutBinding.chord("key.keyboard.k", "key.keyboard.space"),
                "Non-modifier chord prefixes must be rejected");
    }

    private static void verifyExactDuplicateValidation() {
        ShortcutBindings defaults = ShortcutBindings.defaults();
        check(defaults.exactDuplicateFor(
                        ShortcutAction.MINIMAP_ZOOM_IN,
                        defaults.binding(ShortcutAction.OPEN_WORLD_MAP)
                ).equals(Optional.of(ShortcutAction.OPEN_WORLD_MAP)),
                "The candidate conflict query must identify the owning action");
        expectFailure(() -> defaults.withBinding(
                        ShortcutAction.MINIMAP_ZOOM_IN,
                        defaults.binding(ShortcutAction.OPEN_WORLD_MAP)
                ),
                "An exact duplicate chord must be rejected");
        expectFailure(() -> defaults.withBinding(
                        ShortcutAction.OPEN_COORDINATE_MANAGER,
                        defaults.binding(ShortcutAction.OPEN_WORLD_MAP)
                ),
                "The coordinate-manager shortcut must participate in exact-conflict validation");

        EnumMap<ShortcutAction, ShortcutBinding> incomplete = new EnumMap<>(ShortcutAction.class);
        incomplete.putAll(defaults.asMap());
        incomplete.remove(ShortcutAction.OPEN_COORDINATE_MANAGER);
        expectFailure(() -> new ShortcutBindings(incomplete),
                "A persisted binding set must contain every action");
    }

    private static void verifySpecificityResolution() {
        ShortcutBindings bindings = ShortcutBindings.defaults();
        Set<String> altM = Set.of(ShortcutBindings.KEY_M, ShortcutBinding.LEFT_ALT);
        Set<ShortcutAction> matching = bindings.matchingActions(altM::contains);
        check(matching.contains(ShortcutAction.OPEN_WORLD_MAP)
                        && matching.contains(ShortcutAction.OPEN_SETTINGS),
                "A chord must also match its plain-key prefix before resolution");
        check(bindings.resolveMostSpecific(matching, ignored -> true)
                        .equals(Optional.of(ShortcutAction.OPEN_SETTINGS)),
                "The more specific Alt/Option + M chord must beat plain M");
        check(bindings.resolveMostSpecific(matching, action -> action == ShortcutAction.OPEN_WORLD_MAP)
                        .equals(Optional.of(ShortcutAction.OPEN_WORLD_MAP)),
                "Resolution must skip actions disabled by the current input context");
        check(ShortcutBinding.chord("key.keyboard.k", ShortcutBinding.LEFT_ALT)
                        .isStrictlyMoreSpecificThan(ShortcutBinding.key("key.keyboard.k")),
                "Strict chord specificity must require the same primary key and extra modifiers");
    }

    private static void verifySinglePressEdges() {
        ShortcutInputTracker tracker = new ShortcutInputTracker();
        ShortcutBindings bindings = ShortcutBindings.defaults();
        check(tracker.poll(bindings, none(), ignored -> true, false).isEmpty(),
                "An idle keyboard must not emit an action");
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_M), ignored -> true, false)
                        .equals(Optional.of(ShortcutAction.OPEN_WORLD_MAP)),
                "The first M edge must emit the map action");
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_M), ignored -> true, false).isEmpty(),
                "Holding M must not repeat the map action");
        check(tracker.poll(bindings, none(), ignored -> true, false).isEmpty(),
                "Releasing a shortcut must not emit an action");
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_M), ignored -> true, false)
                        .equals(Optional.of(ShortcutAction.OPEN_WORLD_MAP)),
                "Pressing M again after release must create a new edge");

        tracker = new ShortcutInputTracker();
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_B), ignored -> true, false)
                        .equals(Optional.of(ShortcutAction.OPEN_COORDINATE_MANAGER)),
                "The first B edge must emit the coordinate-manager action");
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_B), ignored -> true, false).isEmpty(),
                "Holding B must not repeat the coordinate-manager action");
        tracker.poll(bindings, none(), ignored -> true, false);
        check(tracker.poll(
                        bindings,
                        pressed(ShortcutBindings.KEY_B),
                        action -> action != ShortcutAction.OPEN_COORDINATE_MANAGER,
                        false
                ).isEmpty(),
                "A disabled coordinate-manager context must suppress B");
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_B), ignored -> true, false).isEmpty(),
                "B held when text entry loses focus must not leak into manager dispatch");
        tracker.poll(bindings, none(), ignored -> true, false);
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_B), ignored -> true, false)
                        .equals(Optional.of(ShortcutAction.OPEN_COORDINATE_MANAGER)),
                "A fresh B edge after leaving text entry must open the coordinate manager");

        tracker = new ShortcutInputTracker();
        check(tracker.pollAll(
                        bindings,
                        pressed(ShortcutBindings.KEY_B, ShortcutBindings.KEY_UP),
                        ignored -> true,
                        false
                ).equals(List.of(
                        ShortcutAction.OPEN_COORDINATE_MANAGER,
                        ShortcutAction.MINIMAP_ZOOM_IN
                )),
                "Screen-opening actions must resolve before simultaneous minimap adjustments");

        tracker = new ShortcutInputTracker();
        check(tracker.poll(bindings,
                        pressed(ShortcutBindings.KEY_M, ShortcutBinding.LEFT_ALT),
                        ignored -> true,
                        false).equals(Optional.of(ShortcutAction.OPEN_SETTINGS)),
                "A simultaneous Alt/Option + M edge must emit only the settings action");

        tracker = new ShortcutInputTracker();
        check(tracker.pollAll(bindings,
                        pressed(ShortcutBindings.KEY_UP, ShortcutBindings.KEY_LEFT),
                        ignored -> true,
                        false).equals(List.of(
                                ShortcutAction.MINIMAP_ZOOM_IN,
                                ShortcutAction.MINIMAP_FRAME_GROW
                        )),
                "Independent simultaneous primary keys must each emit one edge action");
    }

    private static void verifyCapturePause() {
        ShortcutInputTracker tracker = new ShortcutInputTracker();
        ShortcutBindings bindings = ShortcutBindings.defaults();
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_M), ignored -> true, true).isEmpty(),
                "Shortcut capture must pause action dispatch");
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_M), ignored -> true, false).isEmpty(),
                "A key held when capture ends must not leak into normal input");
        tracker.poll(bindings, none(), ignored -> true, false);
        check(tracker.poll(bindings, pressed(ShortcutBindings.KEY_M), ignored -> true, false)
                        .equals(Optional.of(ShortcutAction.OPEN_WORLD_MAP)),
                "A fresh edge after capture ends must dispatch normally");
    }

    private static void verifyBindingReplacementSynchronization() {
        ShortcutInputTracker tracker = new ShortcutInputTracker();
        ShortcutBindings defaults = ShortcutBindings.defaults();
        ShortcutBindings changed = defaults.withBinding(
                ShortcutAction.OPEN_WORLD_MAP,
                ShortcutBinding.key("key.keyboard.g")
        );
        tracker.poll(defaults, none(), ignored -> true, false);
        check(tracker.poll(changed, pressed("key.keyboard.g"), ignored -> true, false).isEmpty(),
                "Replacing bindings while their new key is held must synchronize without firing");
        check(tracker.poll(changed, pressed("key.keyboard.g"), ignored -> true, false).isEmpty(),
                "A synchronized held replacement key must remain edge-suppressed");
        tracker.poll(changed, none(), ignored -> true, false);
        check(tracker.poll(changed, pressed("key.keyboard.g"), ignored -> true, false)
                        .equals(Optional.of(ShortcutAction.OPEN_WORLD_MAP)),
                "A replaced binding must work after a full release and new press");
    }

    private static void verifyStableActionIds() {
        check(ShortcutAction.OPEN_COORDINATE_MANAGER.serializedName().equals("open_coordinate_manager"),
                "The coordinate-manager shortcut must keep its stable persisted ID");
        for (ShortcutAction action : ShortcutAction.values()) {
            check(ShortcutAction.fromSerializedName(action.serializedName()).equals(Optional.of(action)),
                    "Every shortcut action must round-trip through its stable ID");
        }
        check(ShortcutAction.fromSerializedName("future_action").isEmpty(),
                "Unknown shortcut action IDs must remain distinguishable");
    }

    private static ShortcutKeyState none() {
        return ignored -> false;
    }

    private static ShortcutKeyState pressed(String... keys) {
        Set<String> pressed = Set.of(keys);
        return pressed::contains;
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}
