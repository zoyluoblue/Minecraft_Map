package com.zoyluo.minecraftmap.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;
import com.zoyluo.minecraftmap.input.ShortcutAction;
import com.zoyluo.minecraftmap.input.ShortcutBinding;
import com.zoyluo.minecraftmap.input.ShortcutBindings;
import com.zoyluo.minecraftmap.radar.RadarEntityFilter;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

public final class MapConfigCodec {
    public static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .create();
    private static final Set<String> LEGACY_FLAT_FIELDS = Set.of(
            "performancePreset",
            "radarRangeBlocks",
            "diskCacheBytes",
            "activeCacheBytes",
            "entityRadarEnabled",
            "detailedRendering"
    );

    public MapConfig decode(String json) throws IOException {
        Objects.requireNonNull(json, "json");
        return decodeDocument(json.getBytes(StandardCharsets.UTF_8)).config();
    }

    public String encode(MapConfig config) {
        return new String(encodeDocument(config, new JsonObject()), StandardCharsets.UTF_8);
    }

    DecodedConfig decodeDocument(byte[] bytes) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IOException("Config root must be an object");
            }
            JsonObject root = parsed.getAsJsonObject();
            int schemaVersion = integer(root, "schemaVersion", SCHEMA_VERSION);
            if (schemaVersion != SCHEMA_VERSION) {
                throw new UnsupportedDataVersionException("config", schemaVersion, SCHEMA_VERSION);
            }

            MapConfig defaults = MapConfig.defaults();
            JsonObject minimapObject = object(root, "minimap");
            MapConfig.MinimapSettings minimapDefaults = defaults.minimap();
            MapConfig.MinimapSettings minimap = new MapConfig.MinimapSettings(
                    bool(minimapObject, "enabled", minimapDefaults.enabled()),
                    minimapShape(text(minimapObject, "shape", null), minimapDefaults.shape()),
                    minimapCorner(text(minimapObject, "corner", null), minimapDefaults.corner()),
                    integer(minimapObject, "size", minimapDefaults.size()),
                    integer(minimapObject, "margin", minimapDefaults.margin()),
                    decimal(minimapObject, "zoom", minimapDefaults.zoom()),
                    minimapOrientation(
                            text(minimapObject, "orientation", null),
                            minimapDefaults.orientation()
                    ),
                    bool(minimapObject, "border", minimapDefaults.border()),
                    decimal(minimapObject, "opacity", minimapDefaults.opacity()),
                    bool(minimapObject, "showCoordinates", minimapDefaults.showCoordinates()),
                    bool(minimapObject, "showCardinals", minimapDefaults.showCardinals()),
                    bool(minimapObject, "showBiome", minimapDefaults.showBiome()),
                    bool(minimapObject, "showHeight", minimapDefaults.showHeight()),
                    bool(minimapObject, "showChunkBoundaries", minimapDefaults.showChunkBoundaries()),
                    bool(minimapObject, "showWaypointDistance", minimapDefaults.showWaypointDistance()),
                    decimal(minimapObject, "guiScale", minimapDefaults.guiScale())
            );

            JsonObject worldObject = object(root, "worldMap");
            MapConfig.WorldMapSettings worldDefaults = defaults.worldMap();
            boolean caveModeManuallyEnabled = bool(
                    worldObject,
                    "caveModeManuallyEnabled",
                    worldDefaults.caveModeManuallyEnabled()
            );
            boolean sliceFollowsPlayer = bool(
                    worldObject,
                    "sliceFollowsPlayer",
                    worldDefaults.sliceFollowsPlayer()
            );
            int lockedSliceLayer = integer(
                    worldObject,
                    "lockedSliceLayer",
                    worldDefaults.lockedSliceLayer()
            );
            MapConfig.WorldMapSettings worldMap = new MapConfig.WorldMapSettings(
                    decimal(worldObject, "defaultZoom", worldDefaults.defaultZoom()),
                    caveModeManuallyEnabled,
                    sliceFollowsPlayer,
                    lockedSliceLayer,
                    dimensionViews(
                            object(worldObject, "dimensionViews"),
                            caveModeManuallyEnabled,
                            sliceFollowsPlayer
                    )
            );

            JsonObject radarObject = object(root, "radar");
            MapConfig.RadarSettings radar = new MapConfig.RadarSettings(
                    bool(
                            radarObject,
                            "enabled",
                            bool(root, "entityRadarEnabled", defaults.entityRadarEnabled())
                    ),
                    integer(
                            radarObject,
                            "rangeBlocks",
                            integer(root, "radarRangeBlocks", defaults.radarRangeBlocks())
                    ),
                    stringSet(radarObject, "excludedEntityTypeIds", defaults.radar().excludedEntityTypeIds())
            );

            JsonObject waypointObject = object(root, "waypoints");
            MapConfig.WaypointSettings waypointDefaults = defaults.waypoints();
            MapConfig.WaypointSettings waypoints = new MapConfig.WaypointSettings(
                    bool(waypointObject, "beaconEnabled", waypointDefaults.beaconEnabled()),
                    bool(
                            waypointObject,
                            "edgeIndicatorEnabled",
                            waypointDefaults.edgeIndicatorEnabled()
                    ),
                    text(waypointObject, "defaultGroup", waypointDefaults.defaultGroup()),
                    integer(waypointObject, "defaultColorRgb", waypointDefaults.defaultColorRgb()),
                    text(waypointObject, "defaultIconId", waypointDefaults.defaultIconId()),
                    bool(waypointObject, "teleportConfirmation", waypointDefaults.teleportConfirmation())
            );

            MapConfig.RenderingMode renderingMode = renderingMode(
                    text(root, "renderingMode", null),
                    bool(root, "detailedRendering", defaults.detailedRendering())
                            ? MapConfig.RenderingMode.DETAILED
                            : MapConfig.RenderingMode.FAST
            );

            JsonObject performanceObject = object(root, "performance");
            MapConfig.PerformanceSettings performance = new MapConfig.PerformanceSettings(
                    PerformancePreset.parseOrDefault(text(
                            performanceObject,
                            "preset",
                            text(root, "performancePreset", defaults.performancePreset().serializedName())
                    )),
                    longValue(
                            performanceObject,
                            "diskCacheBytes",
                            longValue(root, "diskCacheBytes", defaults.diskCacheBytes())
                    ),
                    longValue(
                            performanceObject,
                            "activeCacheBytes",
                            longValue(root, "activeCacheBytes", defaults.activeCacheBytes())
                    )
            );

            MapConfig config = new MapConfig(
                    minimap,
                    worldMap,
                    radar,
                    waypoints,
                    renderingMode,
                    performance,
                    bool(root, "fairPlayMode", defaults.fairPlayMode()),
                    bool(root, "privacyMode", defaults.privacyMode()),
                    bool(root, "reducedMotion", defaults.reducedMotion()),
                    bool(root, "serverRulesWarningShown", defaults.serverRulesWarningShown()),
                    shortcutBindings(object(root, "controls"), defaults.controls())
            );

            JsonObject extensions = root.deepCopy();
            extensions.remove("schemaVersion");
            LEGACY_FLAT_FIELDS.forEach(extensions::remove);
            return new DecodedConfig(config, extensions);
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException exception) {
            throw new IOException("Config JSON is invalid", exception);
        }
    }

    byte[] encodeDocument(MapConfig config, JsonObject extensionFields) {
        Objects.requireNonNull(config, "config");
        JsonObject root = extensionFields == null ? new JsonObject() : extensionFields.deepCopy();
        LEGACY_FLAT_FIELDS.forEach(root::remove);
        root.addProperty("schemaVersion", SCHEMA_VERSION);

        MapConfig.MinimapSettings minimap = config.minimap();
        JsonObject minimapObject = object(root, "minimap");
        minimapObject.addProperty("enabled", minimap.enabled());
        minimapObject.addProperty("shape", minimap.shape().serializedName());
        minimapObject.addProperty("corner", minimap.corner().serializedName());
        minimapObject.addProperty("size", minimap.size());
        minimapObject.addProperty("margin", minimap.margin());
        minimapObject.addProperty("zoom", minimap.zoom());
        minimapObject.addProperty("orientation", minimap.orientation().serializedName());
        minimapObject.addProperty("border", minimap.border());
        minimapObject.addProperty("opacity", minimap.opacity());
        minimapObject.addProperty("showCoordinates", minimap.showCoordinates());
        minimapObject.addProperty("showCardinals", minimap.showCardinals());
        minimapObject.addProperty("showBiome", minimap.showBiome());
        minimapObject.addProperty("showHeight", minimap.showHeight());
        minimapObject.addProperty("showChunkBoundaries", minimap.showChunkBoundaries());
        minimapObject.addProperty("showWaypointDistance", minimap.showWaypointDistance());
        minimapObject.addProperty("guiScale", minimap.guiScale());
        root.add("minimap", minimapObject);

        MapConfig.WorldMapSettings world = config.worldMap();
        JsonObject worldObject = object(root, "worldMap");
        worldObject.addProperty("defaultZoom", world.defaultZoom());
        worldObject.addProperty("caveModeManuallyEnabled", world.caveModeManuallyEnabled());
        worldObject.addProperty("sliceFollowsPlayer", world.sliceFollowsPlayer());
        worldObject.addProperty("lockedSliceLayer", world.lockedSliceLayer());
        JsonObject views = new JsonObject();
        new TreeMap<>(world.dimensionViews()).forEach((dimensionId, view) -> {
            JsonObject viewObject = new JsonObject();
            viewObject.addProperty("centerX", view.centerX());
            viewObject.addProperty("centerZ", view.centerZ());
            viewObject.addProperty("zoom", view.zoom());
            viewObject.addProperty("lockedSliceLayer", view.lockedSliceLayer());
            viewObject.addProperty("layerMode", view.layerMode().serializedName());
            views.add(dimensionId, viewObject);
        });
        worldObject.add("dimensionViews", views);
        root.add("worldMap", worldObject);

        JsonObject radar = object(root, "radar");
        radar.addProperty("enabled", config.radar().enabled());
        radar.addProperty("rangeBlocks", config.radar().rangeBlocks());
        JsonArray excludedEntityTypeIds = new JsonArray();
        new java.util.TreeSet<>(config.radar().excludedEntityTypeIds())
                .forEach(excludedEntityTypeIds::add);
        radar.add("excludedEntityTypeIds", excludedEntityTypeIds);
        root.add("radar", radar);

        JsonObject waypoints = object(root, "waypoints");
        waypoints.addProperty("beaconEnabled", config.waypoints().beaconEnabled());
        waypoints.addProperty("edgeIndicatorEnabled", config.waypoints().edgeIndicatorEnabled());
        waypoints.addProperty("defaultGroup", config.waypoints().defaultGroup());
        waypoints.addProperty("defaultColorRgb", config.waypoints().defaultColorRgb());
        waypoints.addProperty("defaultIconId", config.waypoints().defaultIconId());
        waypoints.addProperty("teleportConfirmation", config.waypoints().teleportConfirmation());
        root.add("waypoints", waypoints);

        root.addProperty("renderingMode", config.renderingMode().serializedName());
        JsonObject performance = object(root, "performance");
        performance.addProperty("preset", config.performance().preset().serializedName());
        performance.addProperty("diskCacheBytes", config.performance().diskCacheBytes());
        performance.addProperty("activeCacheBytes", config.performance().activeCacheBytes());
        root.add("performance", performance);
        root.addProperty("fairPlayMode", config.fairPlayMode());
        root.addProperty("privacyMode", config.privacyMode());
        root.addProperty("reducedMotion", config.reducedMotion());
        root.addProperty("serverRulesWarningShown", config.serverRulesWarningShown());
        JsonObject controls = new JsonObject();
        for (ShortcutAction action : ShortcutAction.values()) {
            ShortcutBinding binding = config.controls().binding(action);
            JsonObject encodedBinding = new JsonObject();
            encodedBinding.addProperty("primaryKey", binding.primaryKeyId());
            JsonArray modifiers = new JsonArray();
            binding.modifierKeyIds().forEach(modifiers::add);
            encodedBinding.add("modifiers", modifiers);
            controls.add(action.serializedName(), encodedBinding);
        }
        root.add("controls", controls);
        return GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    private static ShortcutBindings shortcutBindings(JsonObject controls, ShortcutBindings fallback) {
        EnumMap<ShortcutAction, ShortcutBinding> decoded = new EnumMap<>(ShortcutAction.class);
        decoded.putAll(fallback.asMap());
        for (ShortcutAction action : ShortcutAction.values()) {
            JsonElement value = controls.get(action.serializedName());
            if (value == null || !value.isJsonObject()) {
                continue;
            }
            try {
                JsonObject binding = value.getAsJsonObject();
                String primary = text(binding, "primaryKey", null);
                if (primary == null) {
                    continue;
                }
                JsonElement modifiersValue = binding.get("modifiers");
                if (modifiersValue == null || !modifiersValue.isJsonArray()
                        || modifiersValue.getAsJsonArray().size() > 8) {
                    continue;
                }
                java.util.ArrayList<String> modifiers = new java.util.ArrayList<>();
                boolean valid = true;
                for (JsonElement modifier : modifiersValue.getAsJsonArray()) {
                    if (!modifier.isJsonPrimitive() || !modifier.getAsJsonPrimitive().isString()) {
                        valid = false;
                        break;
                    }
                    modifiers.add(modifier.getAsString());
                }
                if (valid) {
                    decoded.put(action, new ShortcutBinding(primary, modifiers));
                }
            } catch (IllegalArgumentException | IllegalStateException ignored) {
                // One malformed optional binding falls back without rejecting the full config.
            }
        }
        try {
            return new ShortcutBindings(decoded);
        } catch (IllegalArgumentException conflict) {
            // A hand-edited exact duplicate cannot be represented safely; use the complete defaults.
            return fallback;
        }
    }

    private static Map<String, MapConfig.DimensionView> dimensionViews(
            JsonObject views,
            boolean caveModeManuallyEnabled,
            boolean sliceFollowsPlayer
    ) {
        if (views.size() > 128) {
            throw new IllegalArgumentException("dimensionViews exceeds the supported limit");
        }
        Map<String, MapConfig.DimensionView> decoded = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : views.entrySet()) {
            JsonObject value = entry.getValue().getAsJsonObject();
            decoded.put(entry.getKey(), new MapConfig.DimensionView(
                    decimal(value, "centerX", 0.0),
                    decimal(value, "centerZ", 0.0),
                    decimal(value, "zoom", 1.0),
                    integer(value, "lockedSliceLayer", 0),
                    dimensionLayerMode(
                            text(value, "layerMode", null),
                            legacyDimensionLayerMode(
                                    entry.getKey(),
                                    caveModeManuallyEnabled,
                                    sliceFollowsPlayer
                            )
                    )
            ));
        }
        return decoded;
    }

    private static MapConfig.DimensionLayerMode legacyDimensionLayerMode(
            String dimensionId,
            boolean caveModeManuallyEnabled,
            boolean sliceFollowsPlayer
    ) {
        boolean cave = "minecraft:the_nether".equals(dimensionId)
                || "minecraft:overworld".equals(dimensionId) && caveModeManuallyEnabled;
        if (!cave) {
            return MapConfig.DimensionLayerMode.SURFACE;
        }
        return sliceFollowsPlayer
                ? MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                : MapConfig.DimensionLayerMode.LOCKED_SLICE;
    }

    private static MapConfig.DimensionLayerMode dimensionLayerMode(
            String serializedName,
            MapConfig.DimensionLayerMode fallback
    ) {
        if (serializedName != null) {
            for (MapConfig.DimensionLayerMode mode : MapConfig.DimensionLayerMode.values()) {
                if (mode.serializedName().equals(serializedName)) {
                    return mode;
                }
            }
        }
        return fallback;
    }

    private static JsonObject object(JsonObject root, String key) {
        JsonElement value = root.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject().deepCopy() : new JsonObject();
    }

    private static String text(JsonObject root, String key, String fallback) {
        JsonElement value = root.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsString();
    }

    private static int integer(JsonObject root, String key, int fallback) {
        JsonElement value = root.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsInt();
    }

    private static long longValue(JsonObject root, String key, long fallback) {
        JsonElement value = root.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsLong();
    }

    private static double decimal(JsonObject root, String key, double fallback) {
        JsonElement value = root.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsDouble();
    }

    private static boolean bool(JsonObject root, String key, boolean fallback) {
        JsonElement value = root.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsBoolean();
    }

    private static Set<String> stringSet(JsonObject root, String key, Set<String> fallback) {
        JsonElement value = root.get(key);
        if (value == null || value.isJsonNull()) {
            return fallback;
        }
        if (!value.isJsonArray()) {
            throw new IllegalArgumentException(key + " must be an array");
        }
        if (value.getAsJsonArray().size() > 512) {
            throw new IllegalArgumentException(key + " exceeds the supported limit");
        }
        java.util.LinkedHashSet<String> decoded = new java.util.LinkedHashSet<>();
        for (JsonElement entry : value.getAsJsonArray()) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) {
                continue;
            }
            String candidate = entry.getAsString();
            Identifier identifier = candidate.length() <= RadarEntityFilter.MAXIMUM_ENTITY_TYPE_ID_LENGTH
                    ? Identifier.tryParse(candidate)
                    : null;
            if (identifier == null || !identifier.toString().equals(candidate)) {
                continue;
            }
            decoded.add(candidate);
        }
        return Set.copyOf(decoded);
    }

    private static MapConfig.MinimapShape minimapShape(
            String value,
            MapConfig.MinimapShape fallback
    ) {
        for (MapConfig.MinimapShape candidate : MapConfig.MinimapShape.values()) {
            if (candidate.serializedName().equals(value)) {
                return candidate;
            }
        }
        return fallback;
    }

    private static MapConfig.MinimapCorner minimapCorner(
            String value,
            MapConfig.MinimapCorner fallback
    ) {
        for (MapConfig.MinimapCorner candidate : MapConfig.MinimapCorner.values()) {
            if (candidate.serializedName().equals(value)) {
                return candidate;
            }
        }
        return fallback;
    }

    private static MapConfig.MinimapOrientation minimapOrientation(
            String value,
            MapConfig.MinimapOrientation fallback
    ) {
        for (MapConfig.MinimapOrientation candidate : MapConfig.MinimapOrientation.values()) {
            if (candidate.serializedName().equals(value)) {
                return candidate;
            }
        }
        return fallback;
    }

    private static MapConfig.RenderingMode renderingMode(
            String value,
            MapConfig.RenderingMode fallback
    ) {
        for (MapConfig.RenderingMode candidate : MapConfig.RenderingMode.values()) {
            if (candidate.serializedName().equals(value)) {
                return candidate;
            }
        }
        return fallback;
    }

    record DecodedConfig(MapConfig config, JsonObject extensionFields) {
        DecodedConfig {
            Objects.requireNonNull(config, "config");
            extensionFields = extensionFields == null ? new JsonObject() : extensionFields.deepCopy();
        }

        @Override
        public JsonObject extensionFields() {
            return extensionFields.deepCopy();
        }
    }
}
