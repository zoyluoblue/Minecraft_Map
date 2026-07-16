package com.zoyluo.minecraftmap.config;

import java.util.Locale;

public enum PerformancePreset {
    POWER_SAVING("power_saving"),
    BALANCED("balanced"),
    HIGH_RESPONSE("high_response");

    private final String serializedName;

    PerformancePreset(String serializedName) {
        this.serializedName = serializedName;
    }

    public String serializedName() {
        return serializedName;
    }

    public static PerformancePreset parseOrDefault(String value) {
        if (value == null) {
            return BALANCED;
        }
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        for (PerformancePreset preset : values()) {
            if (preset.serializedName.equals(normalized)) {
                return preset;
            }
        }
        return BALANCED;
    }
}
