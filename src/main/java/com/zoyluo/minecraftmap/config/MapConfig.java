package com.zoyluo.minecraftmap.config;

import com.zoyluo.minecraftmap.profile.SafePathSegment;
import com.zoyluo.minecraftmap.radar.RadarEntityFilter;
import com.zoyluo.minecraftmap.input.ShortcutBindings;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record MapConfig(
        MinimapSettings minimap,
        WorldMapSettings worldMap,
        RadarSettings radar,
        WaypointSettings waypoints,
        RenderingMode renderingMode,
        PerformanceSettings performance,
        boolean fairPlayMode,
        boolean privacyMode,
        boolean reducedMotion,
        boolean serverRulesWarningShown,
        ShortcutBindings controls
) {
    public static final int MIN_RADAR_RANGE = 16;
    public static final int MAX_RADAR_RANGE = 128;
    public static final int DEFAULT_RADAR_RANGE = 64;
    public static final int MIN_MINIMAP_SIZE = 64;
    public static final int MAX_MINIMAP_SIZE = 256;
    public static final int MINIMAP_SIZE_STEP = 8;
    public static final double MIN_MINIMAP_ZOOM = 0.25D;
    public static final double MAX_MINIMAP_ZOOM = 16.0D;
    public static final double MINIMAP_ZOOM_STEP = 0.25D;
    public static final long MIB = 1024L * 1024L;
    public static final long DEFAULT_DISK_CACHE_BYTES = 512L * MIB;
    public static final long DEFAULT_ACTIVE_CACHE_BYTES = 128L * MIB;
    public static final long MIN_DISK_CACHE_BYTES = 64L * MIB;
    public static final long MAX_DISK_CACHE_BYTES = 16L * 1024L * MIB;
    public static final long MIN_ACTIVE_CACHE_BYTES = 32L * MIB;
    public static final long MAX_ACTIVE_CACHE_BYTES = 2L * 1024L * MIB;

    public MapConfig {
        minimap = Objects.requireNonNull(minimap, "minimap");
        worldMap = Objects.requireNonNull(worldMap, "worldMap");
        radar = Objects.requireNonNull(radar, "radar");
        waypoints = Objects.requireNonNull(waypoints, "waypoints");
        renderingMode = Objects.requireNonNull(renderingMode, "renderingMode");
        performance = Objects.requireNonNull(performance, "performance");
        controls = Objects.requireNonNull(controls, "controls");
    }

    /** Source-compatible constructor for fixtures and call sites that use default controls. */
    public MapConfig(
            MinimapSettings minimap,
            WorldMapSettings worldMap,
            RadarSettings radar,
            WaypointSettings waypoints,
            RenderingMode renderingMode,
            PerformanceSettings performance,
            boolean fairPlayMode,
            boolean privacyMode,
            boolean reducedMotion,
            boolean serverRulesWarningShown
    ) {
        this(minimap, worldMap, radar, waypoints, renderingMode, performance,
                fairPlayMode, privacyMode, reducedMotion, serverRulesWarningShown,
                ShortcutBindings.defaults());
    }

    public MapConfig(
            PerformancePreset performancePreset,
            int radarRangeBlocks,
            long diskCacheBytes,
            long activeCacheBytes,
            boolean fairPlayMode,
            boolean entityRadarEnabled,
            boolean detailedRendering
    ) {
        this(
                MinimapSettings.defaults(),
                WorldMapSettings.defaults(),
                new RadarSettings(entityRadarEnabled, radarRangeBlocks),
                WaypointSettings.defaults(),
                detailedRendering ? RenderingMode.DETAILED : RenderingMode.FAST,
                new PerformanceSettings(performancePreset, diskCacheBytes, activeCacheBytes),
                fairPlayMode,
                false,
                false,
                false,
                ShortcutBindings.defaults()
        );
    }

    public static MapConfig defaults() {
        return new MapConfig(
                MinimapSettings.defaults(),
                WorldMapSettings.defaults(),
                RadarSettings.defaults(),
                WaypointSettings.defaults(),
                RenderingMode.DETAILED,
                PerformanceSettings.defaults(),
                false,
                false,
                false,
                false,
                ShortcutBindings.defaults()
        );
    }

    public PerformancePreset performancePreset() {
        return performance.preset();
    }

    public int radarRangeBlocks() {
        return radar.rangeBlocks();
    }

    public long diskCacheBytes() {
        return performance.diskCacheBytes();
    }

    public long activeCacheBytes() {
        return performance.activeCacheBytes();
    }

    public boolean entityRadarEnabled() {
        return radar.enabled();
    }

    public boolean detailedRendering() {
        return renderingMode == RenderingMode.DETAILED;
    }

    public MapConfig withFairPlayMode(boolean enabled) {
        return new MapConfig(
                minimap,
                worldMap,
                radar,
                waypoints,
                renderingMode,
                performance,
                enabled,
                privacyMode,
                reducedMotion,
                serverRulesWarningShown,
                controls
        );
    }

    public MapConfig withRadarRangeBlocks(int range) {
        return new MapConfig(
                minimap,
                worldMap,
                new RadarSettings(radar.enabled(), range, radar.excludedEntityTypeIds()),
                waypoints,
                renderingMode,
                performance,
                fairPlayMode,
                privacyMode,
                reducedMotion,
                serverRulesWarningShown,
                controls
        );
    }

    public MapConfig withMinimap(MinimapSettings updatedMinimap) {
        return new MapConfig(
                Objects.requireNonNull(updatedMinimap, "updatedMinimap"),
                worldMap,
                radar,
                waypoints,
                renderingMode,
                performance,
                fairPlayMode,
                privacyMode,
                reducedMotion,
                serverRulesWarningShown,
                controls
        );
    }

    public MapConfig withServerRulesWarningShown(boolean shown) {
        return new MapConfig(
                minimap,
                worldMap,
                radar,
                waypoints,
                renderingMode,
                performance,
                fairPlayMode,
                privacyMode,
                reducedMotion,
                shown,
                controls
        );
    }

    public enum MinimapShape {
        SQUARE("square"),
        CIRCLE("circle");

        private final String serializedName;

        MinimapShape(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }
    }

    public enum MinimapCorner {
        TOP_LEFT("top_left"),
        TOP_RIGHT("top_right"),
        TOP_CENTER("top_center"),
        BOTTOM_CENTER("bottom_center"),
        BOTTOM_LEFT("bottom_left"),
        BOTTOM_RIGHT("bottom_right");

        private final String serializedName;

        MinimapCorner(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }
    }

    public enum MinimapOrientation {
        NORTH_FIXED("north_fixed"),
        PLAYER_ROTATED("player_rotated");

        private final String serializedName;

        MinimapOrientation(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }
    }

    public enum RenderingMode {
        DETAILED("detailed"),
        FAST("fast");

        private final String serializedName;

        RenderingMode(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }
    }

    public record MinimapSettings(
            boolean enabled,
            MinimapShape shape,
            MinimapCorner corner,
            int size,
            int margin,
            double zoom,
            MinimapOrientation orientation,
            boolean border,
            double opacity,
            boolean showCoordinates,
            boolean showCardinals,
            boolean showBiome,
            boolean showHeight,
            boolean showChunkBoundaries,
            boolean showWaypointDistance,
            double guiScale
    ) {
        public MinimapSettings {
            shape = Objects.requireNonNull(shape, "shape");
            corner = Objects.requireNonNull(corner, "corner");
            size = clamp(size, MIN_MINIMAP_SIZE, MAX_MINIMAP_SIZE);
            margin = clamp(margin, 0, 64);
            zoom = finiteClamp(zoom, MIN_MINIMAP_ZOOM, MAX_MINIMAP_ZOOM, 1.0);
            orientation = Objects.requireNonNull(orientation, "orientation");
            opacity = finiteClamp(opacity, 0.0, 1.0, 1.0);
            guiScale = finiteClamp(guiScale, 0.5, 4.0, 1.0);
        }

        public static MinimapSettings defaults() {
            return new MinimapSettings(
                    true,
                    MinimapShape.CIRCLE,
                    MinimapCorner.TOP_LEFT,
                    128,
                    8,
                    1.0,
                    MinimapOrientation.NORTH_FIXED,
                    true,
                    1.0,
                    true,
                    true,
                    false,
                    false,
                    false,
                    true,
                    1.0
            );
        }

        public MinimapSettings withSize(int updatedSize) {
            return with(updatedSize, zoom);
        }

        public MinimapSettings withZoom(double updatedZoom) {
            return with(size, updatedZoom);
        }

        private MinimapSettings with(int updatedSize, double updatedZoom) {
            return new MinimapSettings(
                    enabled,
                    shape,
                    corner,
                    updatedSize,
                    margin,
                    updatedZoom,
                    orientation,
                    border,
                    opacity,
                    showCoordinates,
                    showCardinals,
                    showBiome,
                    showHeight,
                    showChunkBoundaries,
                    showWaypointDistance,
                    guiScale
            );
        }
    }

    /** Stable per-dimension world-map layer selection persisted in config schema 1. */
    public enum DimensionLayerMode {
        SURFACE("surface"),
        FOLLOW_PLAYER("follow_player"),
        LOCKED_SLICE("locked_slice");

        private final String serializedName;

        DimensionLayerMode(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }
    }

    public record DimensionView(
            double centerX,
            double centerZ,
            double zoom,
            int lockedSliceLayer,
            DimensionLayerMode layerMode
    ) {
        public DimensionView {
            centerX = coordinate(centerX);
            centerZ = coordinate(centerZ);
            zoom = finiteClamp(zoom, 1.0 / 32.0, 8.0, 1.0);
            lockedSliceLayer = clamp(lockedSliceLayer, -128, 128);
            layerMode = Objects.requireNonNull(layerMode, "layerMode");
        }

    }

    public record WorldMapSettings(
            double defaultZoom,
            boolean caveModeManuallyEnabled,
            boolean sliceFollowsPlayer,
            int lockedSliceLayer,
            Map<String, DimensionView> dimensionViews
    ) {
        public WorldMapSettings {
            defaultZoom = finiteClamp(defaultZoom, 1.0 / 32.0, 8.0, 1.0);
            lockedSliceLayer = clamp(lockedSliceLayer, -128, 128);
            Objects.requireNonNull(dimensionViews, "dimensionViews");
            if (dimensionViews.size() > 128) {
                throw new IllegalArgumentException("dimensionViews exceeds the supported limit");
            }
            LinkedHashMap<String, DimensionView> safeViews = new LinkedHashMap<>();
            dimensionViews.forEach((dimensionId, view) -> {
                SafePathSegment.encodeDimensionId(dimensionId);
                safeViews.put(dimensionId, Objects.requireNonNull(view, "dimensionView"));
            });
            dimensionViews = Map.copyOf(safeViews);
        }

        public static WorldMapSettings defaults() {
            return new WorldMapSettings(1.0, false, true, 0, Map.of());
        }
    }

    public record RadarSettings(boolean enabled, int rangeBlocks, Set<String> excludedEntityTypeIds) {
        public RadarSettings {
            rangeBlocks = clamp(rangeBlocks, MIN_RADAR_RANGE, MAX_RADAR_RANGE);
            excludedEntityTypeIds = new RadarEntityFilter(excludedEntityTypeIds).excludedEntityTypeIds();
        }

        public RadarSettings(boolean enabled, int rangeBlocks) {
            this(enabled, rangeBlocks, Set.of());
        }

        public static RadarSettings defaults() {
            return new RadarSettings(true, DEFAULT_RADAR_RANGE, Set.of());
        }

        public RadarEntityFilter filter() {
            return new RadarEntityFilter(excludedEntityTypeIds);
        }
    }

    public record WaypointSettings(
            boolean beaconEnabled,
            boolean edgeIndicatorEnabled,
            String defaultGroup,
            int defaultColorRgb,
            String defaultIconId,
            boolean teleportConfirmation
    ) {
        public WaypointSettings {
            defaultGroup = requireWaypointText(defaultGroup, "defaultGroup", 64, true);
            if (!java.util.Set.of("general", "base", "resources", "danger").contains(defaultGroup)) {
                throw new IllegalArgumentException("defaultGroup must be one of the fixed waypoint groups");
            }
            if (defaultColorRgb < 0 || defaultColorRgb > 0xFFFFFF) {
                throw new IllegalArgumentException("defaultColorRgb must be between 0x000000 and 0xFFFFFF");
            }
            defaultIconId = requireWaypointText(defaultIconId, "defaultIconId", 128, true);
            if (defaultIconId.indexOf(':') <= 0
                    || defaultIconId.contains("..")
                    || !defaultIconId.matches("[a-z0-9_.-]+:[a-z0-9/._-]+")) {
                throw new IllegalArgumentException("defaultIconId must be a stable namespaced identifier");
            }
        }

        /** Source-compatible constructor retained for fixtures and older integrations. */
        public WaypointSettings(boolean beaconEnabled, boolean edgeIndicatorEnabled) {
            this(beaconEnabled, edgeIndicatorEnabled, "general", 0x35CFF2,
                    "minecraft_map:marker", true);
        }

        public static WaypointSettings defaults() {
            return new WaypointSettings(true, true, "general", 0x35CFF2,
                    "minecraft_map:marker", true);
        }
    }

    public record PerformanceSettings(
            PerformancePreset preset,
            long diskCacheBytes,
            long activeCacheBytes
    ) {
        public PerformanceSettings {
            preset = Objects.requireNonNull(preset, "preset");
            diskCacheBytes = clamp(diskCacheBytes, MIN_DISK_CACHE_BYTES, MAX_DISK_CACHE_BYTES);
            activeCacheBytes = clamp(activeCacheBytes, MIN_ACTIVE_CACHE_BYTES, MAX_ACTIVE_CACHE_BYTES);
            activeCacheBytes = Math.min(activeCacheBytes, diskCacheBytes);
        }

        public static PerformanceSettings defaults() {
            return new PerformanceSettings(
                    PerformancePreset.BALANCED,
                    DEFAULT_DISK_CACHE_BYTES,
                    DEFAULT_ACTIVE_CACHE_BYTES
            );
        }
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static long clamp(long value, long minimum, long maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String requireWaypointText(
            String value,
            String fieldName,
            int maximumLength,
            boolean requireNonBlank
    ) {
        Objects.requireNonNull(value, fieldName);
        if (value.length() > maximumLength || requireNonBlank && value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " is outside the supported length");
        }
        value.codePoints().forEach(codePoint -> {
            if (Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException(fieldName + " contains control characters");
            }
        });
        return value;
    }

    private static double finiteClamp(double value, double minimum, double maximum, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static double coordinate(double value) {
        return finiteClamp(value, -30_000_000.0, 30_000_000.0, 0.0);
    }
}
