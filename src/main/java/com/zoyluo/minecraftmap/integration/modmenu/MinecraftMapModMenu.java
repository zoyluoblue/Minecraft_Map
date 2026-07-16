package com.zoyluo.minecraftmap.integration.modmenu;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import com.zoyluo.minecraftmap.MinecraftMapClient;

/** Isolated compile-only adapter; core startup never references Mod Menu types. */
public final class MinecraftMapModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return MinecraftMapClient::createSettingsScreen;
    }
}
