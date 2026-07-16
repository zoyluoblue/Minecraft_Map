package com.zoyluo.minecraftmap.input;

import com.zoyluo.minecraftmap.config.MinimapShortcutAction;
import net.minecraft.client.gui.screen.Screen;

public interface MapScreenActions {
    boolean owns(Screen screen);

    void toggleWorldMap();

    void toggleSettings();

    void toggleCoordinateManager();

    void adjustMinimap(MinimapShortcutAction action);
}
