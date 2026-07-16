package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.Objects;

/** Pure layer selection policy shared by tick processing and verification. */
public final class MapLayerPolicy {
    public static final String OVERWORLD = "minecraft:overworld";
    public static final String NETHER = "minecraft:the_nether";
    public static final String END = "minecraft:the_end";

    private MapLayerPolicy() {
    }

    /**
     * Resolves the active in-world presentation. Legacy manual slice fields remain readable for
     * compatibility, but they do not control the live automatic Overworld/Nether layer.
     */
    public static MapLayer selectLive(
            String dimensionId,
            int playerBlockY,
            MapConfig config,
            boolean overworldCaveActive
    ) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(config, "config");
        if (config.fairPlayMode() || END.equals(dimensionId)) {
            return MapLayer.surface();
        }
        if (NETHER.equals(dimensionId)) {
            return MapLayer.caveAt(playerBlockY - 1);
        }
        if (OVERWORLD.equals(dimensionId) && overworldCaveActive) {
            return MapLayer.caveAt(playerBlockY - 1);
        }
        return MapLayer.surface();
    }

    /** Resolves the persisted manual view retained for schema/UI compatibility. */
    public static MapLayer select(String dimensionId, int playerBlockY, MapConfig config) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(config, "config");
        return switch (configuredMode(dimensionId, config)) {
            case SURFACE -> MapLayer.surface();
            case FOLLOW_PLAYER -> MapLayer.caveAt(playerBlockY);
            case LOCKED_SLICE -> new MapLayer(
                    MapLayer.Kind.CAVE,
                    lockedLayer(dimensionId, config)
            );
        };
    }

    /** Selects an off-dimension/restart view, using the last observed band for follow mode. */
    public static MapLayer selectSavedView(String dimensionId, int fallbackBlockY, MapConfig config) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(config, "config");
        return switch (configuredMode(dimensionId, config)) {
            case SURFACE -> MapLayer.surface();
            case LOCKED_SLICE -> new MapLayer(
                    MapLayer.Kind.CAVE,
                    lockedLayer(dimensionId, config)
            );
            case FOLLOW_PLAYER -> {
                MapConfig.DimensionView saved = config.worldMap().dimensionViews().get(dimensionId);
                yield saved == null
                        ? MapLayer.caveAt(fallbackBlockY)
                        : new MapLayer(MapLayer.Kind.CAVE, saved.lockedSliceLayer());
            }
        };
    }

    /** Resolves the effective presentation mode, including Fair Play's surface-only restriction. */
    public static MapConfig.DimensionLayerMode configuredMode(String dimensionId, MapConfig config) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(config, "config");
        if (config.fairPlayMode()) {
            return MapConfig.DimensionLayerMode.SURFACE;
        }
        return persistedMode(dimensionId, config);
    }

    /** Returns the saved choice without applying Fair Play's temporary presentation restriction. */
    public static MapConfig.DimensionLayerMode persistedMode(String dimensionId, MapConfig config) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(config, "config");
        if (END.equals(dimensionId)) {
            return MapConfig.DimensionLayerMode.SURFACE;
        }
        MapConfig.DimensionView dimensionView = config.worldMap().dimensionViews().get(dimensionId);
        if (OVERWORLD.equals(dimensionId)) {
            if (dimensionView != null) {
                return dimensionView.layerMode();
            }
            if (!config.worldMap().caveModeManuallyEnabled()) {
                return MapConfig.DimensionLayerMode.SURFACE;
            }
            return config.worldMap().sliceFollowsPlayer()
                    ? MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                    : MapConfig.DimensionLayerMode.LOCKED_SLICE;
        }
        if (NETHER.equals(dimensionId)) {
            if (dimensionView != null
                    && dimensionView.layerMode() != MapConfig.DimensionLayerMode.SURFACE) {
                return dimensionView.layerMode();
            }
            return config.worldMap().sliceFollowsPlayer()
                    ? MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                    : MapConfig.DimensionLayerMode.LOCKED_SLICE;
        }
        return MapConfig.DimensionLayerMode.SURFACE;
    }

    public static int lockedLayer(String dimensionId, MapConfig config) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(config, "config");
        MapConfig.DimensionView dimensionView = config.worldMap().dimensionViews().get(dimensionId);
        return dimensionView == null
                ? config.worldMap().lockedSliceLayer()
                : dimensionView.lockedSliceLayer();
    }
}
