package com.zoyluo.minecraftmap.config;

import java.util.Objects;

/** Pure ownership projections and merge for global, per-server, and manual-profile settings. */
public final class ConfigScopes {
    private ConfigScopes() {
    }

    public static MapConfig merge(MapConfig global, MapConfig profile) {
        return merge(global, profile, profile);
    }

    public static MapConfig merge(MapConfig global, MapConfig server, MapConfig profile) {
        Objects.requireNonNull(global, "global");
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(profile, "profile");
        return new MapConfig(
                global.minimap(),
                profile.worldMap(),
                profile.radar(),
                mergeWaypointScopes(global.waypoints(), profile.waypoints()),
                global.renderingMode(),
                global.performance(),
                server.fairPlayMode(),
                global.privacyMode(),
                global.reducedMotion(),
                server.serverRulesWarningShown(),
                global.controls()
        );
    }

    public static MapConfig globalProjection(MapConfig merged) {
        Objects.requireNonNull(merged, "merged");
        MapConfig defaults = MapConfig.defaults();
        return new MapConfig(
                merged.minimap(),
                defaults.worldMap(),
                defaults.radar(),
                new MapConfig.WaypointSettings(
                        defaults.waypoints().beaconEnabled(),
                        defaults.waypoints().edgeIndicatorEnabled(),
                        merged.waypoints().defaultGroup(),
                        merged.waypoints().defaultColorRgb(),
                        merged.waypoints().defaultIconId(),
                        merged.waypoints().teleportConfirmation()
                ),
                merged.renderingMode(),
                merged.performance(),
                false,
                merged.privacyMode(),
                merged.reducedMotion(),
                false,
                merged.controls()
        );
    }

    public static MapConfig serverProjection(MapConfig merged) {
        Objects.requireNonNull(merged, "merged");
        MapConfig defaults = MapConfig.defaults();
        return new MapConfig(
                defaults.minimap(),
                defaults.worldMap(),
                defaults.radar(),
                defaults.waypoints(),
                defaults.renderingMode(),
                defaults.performance(),
                merged.fairPlayMode(),
                false,
                false,
                merged.serverRulesWarningShown(),
                defaults.controls()
        );
    }

    public static MapConfig profileProjection(MapConfig merged) {
        Objects.requireNonNull(merged, "merged");
        MapConfig defaults = MapConfig.defaults();
        return new MapConfig(
                defaults.minimap(),
                merged.worldMap(),
                merged.radar(),
                new MapConfig.WaypointSettings(
                        merged.waypoints().beaconEnabled(),
                        merged.waypoints().edgeIndicatorEnabled(),
                        defaults.waypoints().defaultGroup(),
                        defaults.waypoints().defaultColorRgb(),
                        defaults.waypoints().defaultIconId(),
                        defaults.waypoints().teleportConfirmation()
                ),
                defaults.renderingMode(),
                defaults.performance(),
                false,
                false,
                false,
                false,
                defaults.controls()
        );
    }

    private static MapConfig.WaypointSettings mergeWaypointScopes(
            MapConfig.WaypointSettings global,
            MapConfig.WaypointSettings profile
    ) {
        return new MapConfig.WaypointSettings(
                profile.beaconEnabled(),
                profile.edgeIndicatorEnabled(),
                global.defaultGroup(),
                global.defaultColorRgb(),
                global.defaultIconId(),
                global.teleportConfirmation()
        );
    }
}
