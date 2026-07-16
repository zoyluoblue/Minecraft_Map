package com.zoyluo.minecraftmap.input;

import java.util.Objects;
import java.util.Optional;

/** Stable actions addressable by configurable keyboard shortcuts. */
public enum ShortcutAction {
    OPEN_WORLD_MAP("open_world_map", 1),
    OPEN_SETTINGS("open_settings", 0),
    OPEN_COORDINATE_MANAGER("open_coordinate_manager", 2),
    MINIMAP_ZOOM_IN("minimap_zoom_in", 3),
    MINIMAP_ZOOM_OUT("minimap_zoom_out", 4),
    MINIMAP_FRAME_GROW("minimap_frame_grow", 5),
    MINIMAP_FRAME_SHRINK("minimap_frame_shrink", 6);

    private final String serializedName;
    private final int resolutionPriority;

    ShortcutAction(String serializedName, int resolutionPriority) {
        this.serializedName = serializedName;
        this.resolutionPriority = resolutionPriority;
    }

    public String serializedName() {
        return serializedName;
    }

    int resolutionPriority() {
        return resolutionPriority;
    }

    public static Optional<ShortcutAction> fromSerializedName(String serializedName) {
        Objects.requireNonNull(serializedName, "serializedName");
        for (ShortcutAction action : values()) {
            if (action.serializedName.equals(serializedName)) {
                return Optional.of(action);
            }
        }
        return Optional.empty();
    }
}
