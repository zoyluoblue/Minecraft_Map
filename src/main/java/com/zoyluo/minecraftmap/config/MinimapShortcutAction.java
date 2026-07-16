package com.zoyluo.minecraftmap.config;

import java.util.Objects;

/** Fixed in-game shortcuts for bounded minimap zoom and frame-size changes. */
public enum MinimapShortcutAction {
    ZOOM_IN,
    ZOOM_OUT,
    FRAME_GROW,
    FRAME_SHRINK;

    public MapConfig.MinimapSettings apply(MapConfig.MinimapSettings settings) {
        Objects.requireNonNull(settings, "settings");
        return switch (this) {
            case ZOOM_IN -> settings.withZoom(settings.zoom() + MapConfig.MINIMAP_ZOOM_STEP);
            case ZOOM_OUT -> settings.withZoom(settings.zoom() - MapConfig.MINIMAP_ZOOM_STEP);
            case FRAME_GROW -> settings.withSize(settings.size() + MapConfig.MINIMAP_SIZE_STEP);
            case FRAME_SHRINK -> settings.withSize(settings.size() - MapConfig.MINIMAP_SIZE_STEP);
        };
    }
}
