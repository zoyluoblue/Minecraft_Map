package com.zoyluo.minecraftmap.input;

import com.zoyluo.minecraftmap.config.MinimapShortcutAction;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.util.InputUtil;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class MapInputRouter {
    private final MapScreenActions actions;
    private final Supplier<ShortcutBindings> bindingsProvider;
    private final BooleanSupplier capturePausedProvider;
    private final ShortcutInputTracker inputTracker = new ShortcutInputTracker();

    /** Compatibility constructor retaining the original fixed defaults until config is wired. */
    public MapInputRouter(MapScreenActions actions) {
        this(actions, ShortcutBindings::defaults, () -> false);
    }

    public MapInputRouter(
            MapScreenActions actions,
            Supplier<ShortcutBindings> bindingsProvider,
            BooleanSupplier capturePausedProvider
    ) {
        this.actions = Objects.requireNonNull(actions, "actions");
        this.bindingsProvider = Objects.requireNonNull(bindingsProvider, "bindingsProvider");
        this.capturePausedProvider = Objects.requireNonNull(capturePausedProvider, "capturePausedProvider");
    }

    public void tick(MinecraftClient client) {
        Objects.requireNonNull(client, "client");
        long window = client.getWindow().getHandle();
        Screen current = client.currentScreen;
        boolean textEntryFocused = current != null && current.getFocused() instanceof TextFieldWidget;
        boolean safeContext = (current == null || actions.owns(current)) && !textEntryFocused;
        ShortcutBindings bindings = Objects.requireNonNull(
                bindingsProvider.get(),
                "bindingsProvider returned null"
        );
        Map<String, Boolean> keySnapshot = new HashMap<>();
        ShortcutKeyState keyState = keyId -> keySnapshot.computeIfAbsent(
                keyId,
                ignored -> isKeyboardKeyPressed(window, keyId)
        );
        for (ShortcutAction action : inputTracker.pollAll(
                bindings,
                keyState,
                action -> available(action, current, safeContext),
                capturePausedProvider.getAsBoolean()
        )) {
            dispatch(action);
            if (action == ShortcutAction.OPEN_SETTINGS
                    || action == ShortcutAction.OPEN_WORLD_MAP
                    || action == ShortcutAction.OPEN_COORDINATE_MANAGER) {
                break;
            }
        }
    }

    public void reset() {
        inputTracker.reset();
    }

    private static boolean available(ShortcutAction action, Screen current, boolean safeContext) {
        return switch (action) {
            case OPEN_SETTINGS, OPEN_WORLD_MAP, OPEN_COORDINATE_MANAGER -> safeContext;
            case MINIMAP_ZOOM_IN, MINIMAP_ZOOM_OUT,
                    MINIMAP_FRAME_GROW, MINIMAP_FRAME_SHRINK -> current == null;
        };
    }

    private void dispatch(ShortcutAction action) {
        switch (action) {
            case OPEN_SETTINGS -> actions.toggleSettings();
            case OPEN_WORLD_MAP -> actions.toggleWorldMap();
            case OPEN_COORDINATE_MANAGER -> actions.toggleCoordinateManager();
            case MINIMAP_ZOOM_IN -> actions.adjustMinimap(MinimapShortcutAction.ZOOM_IN);
            case MINIMAP_ZOOM_OUT -> actions.adjustMinimap(MinimapShortcutAction.ZOOM_OUT);
            case MINIMAP_FRAME_GROW -> actions.adjustMinimap(MinimapShortcutAction.FRAME_GROW);
            case MINIMAP_FRAME_SHRINK -> actions.adjustMinimap(MinimapShortcutAction.FRAME_SHRINK);
        }
    }

    private static boolean isKeyboardKeyPressed(long window, String keyId) {
        try {
            InputUtil.Key key = InputUtil.fromTranslationKey(keyId);
            return key.getCategory() == InputUtil.Type.KEYSYM
                    && InputUtil.isKeyPressed(window, key.getCode());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }
}
