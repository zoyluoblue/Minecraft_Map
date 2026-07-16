package com.zoyluo.minecraftmap.client.ui;

import net.minecraft.text.Text;

/** Translation-only text creation for player-facing UI copy. */
public final class MapUiTexts {
    private MapUiTexts() {
    }

    public static Text message(MapUiModel.Message message) {
        return Text.translatable(message.translationKey(), message.arguments().toArray());
    }

    public static Text status(MapUiModel.Status status) {
        return Text.translatable(status.translationKey());
    }

    public static Text dynamic(Object value) {
        return Text.translatable("screen.minecraft_map.value.dynamic", value);
    }

    public static Text coordinates(double x, double y, double z) {
        return Text.translatable(
                "screen.minecraft_map.value.coordinates_xyz",
                formatCoordinate(x),
                formatCoordinate(y),
                formatCoordinate(z)
        );
    }

    public static String formatCoordinate(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }
}
