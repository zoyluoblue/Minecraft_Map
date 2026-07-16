package com.zoyluo.minecraftmap.client.ui;

import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.radar.RadarPoint;

import java.util.ArrayList;
import java.util.AbstractList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.RandomAccess;
import java.util.Set;
import java.util.UUID;

/**
 * Persistence-independent, immutable data presented by Minecraft Map screens.
 * Runtime services adapt their state into these records; screens never retain
 * mutable config, world, entity, or persistence objects.
 */
public final class MapUiModel {
    private MapUiModel() {
    }

    public enum Status {
        LOADING("screen.minecraft_map.state.loading"),
        READY("screen.minecraft_map.state.ready"),
        EMPTY("screen.minecraft_map.state.empty"),
        ERROR("screen.minecraft_map.state.error"),
        DISABLED("screen.minecraft_map.state.disabled"),
        STALE("screen.minecraft_map.state.stale"),
        SUCCESS("screen.minecraft_map.state.success");

        private final String translationKey;

        Status(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    public record Message(String translationKey, List<String> arguments) {
        public Message {
            requireKey(translationKey, "translationKey");
            arguments = List.copyOf(arguments);
        }

        public static Message of(String translationKey, Object... arguments) {
            List<String> values = new ArrayList<>(arguments.length);
            for (Object argument : arguments) {
                values.add(String.valueOf(argument));
            }
            return new Message(translationKey, values);
        }
    }

    public record ActionResult(Status status, Optional<Message> message) {
        public ActionResult {
            Objects.requireNonNull(status, "status");
            message = Objects.requireNonNull(message, "message");
        }

        public static ActionResult success(String translationKey, Object... arguments) {
            return new ActionResult(Status.SUCCESS, Optional.of(Message.of(translationKey, arguments)));
        }

        public static ActionResult disabled(String translationKey, Object... arguments) {
            return new ActionResult(Status.DISABLED, Optional.of(Message.of(translationKey, arguments)));
        }

        public static ActionResult error(String translationKey, Object... arguments) {
            return new ActionResult(Status.ERROR, Optional.of(Message.of(translationKey, arguments)));
        }

        public static ActionResult loading(String translationKey, Object... arguments) {
            return new ActionResult(Status.LOADING, Optional.of(Message.of(translationKey, arguments)));
        }
    }

    /** Purely in-memory coordinate-list preferences; never part of config or waypoint persistence. */
    public record CoordinateManagerSessionState(
            String search,
            String groupFilter,
            String dimensionFilter,
            String sortName
    ) {
        public CoordinateManagerSessionState {
            search = Objects.requireNonNull(search, "search");
            groupFilter = Objects.requireNonNull(groupFilter, "groupFilter");
            dimensionFilter = Objects.requireNonNull(dimensionFilter, "dimensionFilter");
            sortName = Objects.requireNonNull(sortName, "sortName");
            if (search.length() > 64 || groupFilter.isBlank()
                    || dimensionFilter.isBlank() || sortName.isBlank()) {
                throw new IllegalArgumentException("Invalid coordinate manager session state");
            }
        }

        public static CoordinateManagerSessionState defaults() {
            return new CoordinateManagerSessionState("", "@all", "@all", "DISTANCE");
        }
    }

    public enum ConfigActionKind {
        LAYER_SELECTION,
        FAIR_PLAY_ENABLE
    }

    public enum ConfigActionDurability {
        COMMITTED,
        JOURNALED_PENDING,
        NOT_RECORDED
    }

    /** Identifies one accepted config mutation independently of localized UI messages. */
    public record ConfigActionOperation(long operationId, ConfigActionKind kind) {
        public ConfigActionOperation {
            if (operationId <= 0L) {
                throw new IllegalArgumentException("operationId must be positive");
            }
            Objects.requireNonNull(kind, "kind");
        }
    }

    public record ConfigActionStart(
            Optional<ConfigActionOperation> operation,
            ActionResult result
    ) {
        public ConfigActionStart {
            operation = Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(result, "result");
        }
    }

    public record ConfigActionResult(
            ConfigActionOperation operation,
            ConfigActionDurability durability,
            ActionResult result
    ) {
        public ConfigActionResult {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(durability, "durability");
            Objects.requireNonNull(result, "result");
        }
    }

    public record Viewport(double centerX, double centerZ, double blocksPerPixel) {
        public static final double MIN_BLOCKS_PER_PIXEL = 0.125D;
        /** 512 px canvases therefore consider at most 65 x 65 distinct 256-block tiles. */
        public static final double MAX_BLOCKS_PER_PIXEL = 32.0D;

        public Viewport {
            if (!Double.isFinite(centerX) || !Double.isFinite(centerZ)) {
                throw new IllegalArgumentException("Viewport center must be finite");
            }
            if (!Double.isFinite(blocksPerPixel)
                    || blocksPerPixel < MIN_BLOCKS_PER_PIXEL
                    || blocksPerPixel > MAX_BLOCKS_PER_PIXEL) {
                throw new IllegalArgumentException("blocksPerPixel must be within 0.125..32");
            }
        }

        public Viewport withCenter(double x, double z) {
            return new Viewport(x, z, blocksPerPixel);
        }

        public Viewport withScale(double value) {
            return new Viewport(centerX, centerZ, clamp(value, MIN_BLOCKS_PER_PIXEL, MAX_BLOCKS_PER_PIXEL));
        }
    }

    public record DimensionOption(
            String id,
            String labelKey,
            boolean enabled,
            Optional<String> disabledReasonKey
    ) {
        public DimensionOption {
            requireStableId(id, "id");
            requireKey(labelKey, "labelKey");
            disabledReasonKey = Objects.requireNonNull(disabledReasonKey, "disabledReasonKey");
        }
    }

    public enum LayerSelectionMode {
        SURFACE,
        FOLLOW_PLAYER,
        LOCKED_SLICE
    }

    public record LayerSelection(LayerSelectionMode mode, MapLayer layer) {
        public LayerSelection {
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(layer, "layer");
            if (mode == LayerSelectionMode.SURFACE && layer.kind() != MapLayer.Kind.SURFACE) {
                throw new IllegalArgumentException("Surface selection requires a surface layer");
            }
            if (mode != LayerSelectionMode.SURFACE && layer.kind() != MapLayer.Kind.CAVE) {
                throw new IllegalArgumentException("Cave selection requires a cave layer");
            }
        }
    }

    public record LayerOption(
            LayerSelection selection,
            String labelKey,
            List<String> labelArguments,
            boolean selected,
            boolean enabled,
            Optional<String> disabledReasonKey
    ) {
        public LayerOption {
            Objects.requireNonNull(selection, "selection");
            requireKey(labelKey, "labelKey");
            labelArguments = List.copyOf(labelArguments);
            disabledReasonKey = Objects.requireNonNull(disabledReasonKey, "disabledReasonKey");
        }

        public MapLayer layer() {
            return selection.layer();
        }
    }

    public record TerrainDetails(
            Status status,
            int blockX,
            int blockZ,
            int height,
            String biomeId,
            String blockId,
            Optional<Message> message
    ) {
        public TerrainDetails {
            Objects.requireNonNull(status, "status");
            biomeId = Objects.requireNonNull(biomeId, "biomeId");
            blockId = Objects.requireNonNull(blockId, "blockId");
            message = Objects.requireNonNull(message, "message");
        }

        public static TerrainDetails empty(int blockX, int blockZ) {
            return new TerrainDetails(Status.EMPTY, blockX, blockZ, 0, "minecraft:unknown", "minecraft:air", Optional.empty());
        }
    }

    public record WaypointView(
            UUID id,
            String name,
            int colorArgb,
            String iconId,
            String groupId,
            String dimensionId,
            double x,
            double y,
            double z,
            long createdAtEpochMillis,
            boolean visible,
            boolean deathPoint,
            boolean favorite,
            boolean teleportEnabled,
            Optional<String> teleportDisabledReasonKey
    ) {
        public WaypointView {
            Objects.requireNonNull(id, "id");
            name = Objects.requireNonNull(name, "name");
            requireStableId(iconId, "iconId");
            requireStableId(groupId, "groupId");
            requireStableId(dimensionId, "dimensionId");
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            teleportDisabledReasonKey = Objects.requireNonNull(teleportDisabledReasonKey, "teleportDisabledReasonKey");
        }

        /** Source-compatible constructor for callers that predate favorite coordinates. */
        public WaypointView(
                UUID id,
                String name,
                int colorArgb,
                String iconId,
                String groupId,
                String dimensionId,
                double x,
                double y,
                double z,
                long createdAtEpochMillis,
                boolean visible,
                boolean deathPoint,
                boolean teleportEnabled,
                Optional<String> teleportDisabledReasonKey
        ) {
            this(id, name, colorArgb, iconId, groupId, dimensionId, x, y, z,
                    createdAtEpochMillis, visible, deathPoint, false, teleportEnabled,
                    teleportDisabledReasonKey);
        }

        public WaypointDraft toDraft() {
            return new WaypointDraft(
                    Optional.of(id),
                    name,
                    colorArgb,
                    iconId,
                    groupId,
                    dimensionId,
                    x,
                    y,
                    z,
                    visible,
                    favorite,
                    deathPoint
            );
        }
    }

    public record WaypointDraft(
            Optional<UUID> id,
            String name,
            int colorArgb,
            String iconId,
            String groupId,
            String dimensionId,
            double x,
            double y,
            double z,
            boolean visible,
            boolean favorite,
            boolean deathPoint
    ) {
        public WaypointDraft {
            id = Objects.requireNonNull(id, "id");
            name = Objects.requireNonNull(name, "name");
            requireStableId(iconId, "iconId");
            requireStableId(groupId, "groupId");
            requireStableId(dimensionId, "dimensionId");
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
        }

        /** Source-compatible constructor for callers that predate favorite coordinates. */
        public WaypointDraft(
                Optional<UUID> id,
                String name,
                int colorArgb,
                String iconId,
                String groupId,
                String dimensionId,
                double x,
                double y,
                double z,
                boolean visible,
                boolean deathPoint
        ) {
            this(id, name, colorArgb, iconId, groupId, dimensionId, x, y, z,
                    visible, false, deathPoint);
        }
    }

    public enum WaypointMutationKind {
        CREATE,
        UPDATE,
        VISIBILITY,
        GROUP,
        COLOR,
        FAVORITE,
        DELETE_GROUP,
        RENAME_GROUP,
        DELETE,
        UNDO_DELETE
    }

    public enum WaypointMutationDurability {
        COMMITTED,
        NOT_RECORDED,
        /** The owning UI context ended before durability could be observed. */
        CANCELLED
    }

    /** Stable ownership token for one accepted waypoint JSON mutation. */
    public record WaypointMutationOperation(long operationId, WaypointMutationKind kind) {
        public WaypointMutationOperation {
            if (operationId <= 0L) {
                throw new IllegalArgumentException("operationId must be positive");
            }
            Objects.requireNonNull(kind, "kind");
        }
    }

    /** Immediate admission result; accepted operations remain LOADING until durable completion. */
    public record WaypointMutationStart(
            Optional<WaypointMutationOperation> operation,
            ActionResult result
    ) {
        public WaypointMutationStart {
            operation = Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(result, "result");
        }
    }

    /** Final result permanently bound to its operation ID. */
    public record WaypointMutationResult(
            WaypointMutationOperation operation,
            WaypointMutationDurability durability,
            ActionResult result
    ) {
        public WaypointMutationResult {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(durability, "durability");
            Objects.requireNonNull(result, "result");
        }
    }

    public record WaypointOption(
            String id,
            String labelKey,
            int colorArgb,
            Optional<String> displayName,
            boolean custom
    ) {
        public WaypointOption {
            requireStableId(id, "id");
            requireKey(labelKey, "labelKey");
            displayName = Objects.requireNonNull(displayName, "displayName")
                    .map(value -> {
                        if (value.isBlank() || value.length() > 64) {
                            throw new IllegalArgumentException("displayName is blank or too long");
                        }
                        return value;
                    });
            if (custom && displayName.isEmpty()) {
                throw new IllegalArgumentException("Custom waypoint options require a display name");
            }
        }

        /** Source-compatible constructor for fixed/localized options. */
        public WaypointOption(String id, String labelKey, int colorArgb) {
            this(id, labelKey, colorArgb, Optional.empty(), false);
        }
    }

    public record WorldMapView(
            long revision,
            Status status,
            Optional<Message> statusMessage,
            String profileId,
            String dimensionId,
            MapLayer layer,
            Viewport viewport,
            double playerX,
            double playerY,
            double playerZ,
            float playerYaw,
            List<DimensionOption> dimensions,
            List<LayerOption> layers,
            List<WaypointView> waypoints,
            List<RadarPoint> radarPoints,
            List<WaypointOption> colorOptions,
            List<WaypointOption> iconOptions,
            List<WaypointOption> groupOptions,
            boolean fairPlay,
            boolean privacyMode,
            boolean playerInViewedDimension,
            boolean canUndoWaypointDelete,
            String actualPlayerDimensionId,
            double actualPlayerX,
            double actualPlayerY,
            double actualPlayerZ
    ) {
        public WorldMapView {
            Objects.requireNonNull(status, "status");
            statusMessage = Objects.requireNonNull(statusMessage, "statusMessage");
            requireStableId(profileId, "profileId");
            requireStableId(dimensionId, "dimensionId");
            Objects.requireNonNull(layer, "layer");
            Objects.requireNonNull(viewport, "viewport");
            requireFinite(playerX, "playerX");
            requireFinite(playerY, "playerY");
            requireFinite(playerZ, "playerZ");
            requireFinite(playerYaw, "playerYaw");
            dimensions = List.copyOf(dimensions);
            layers = List.copyOf(layers);
            waypoints = immutableWaypointViews(waypoints);
            radarPoints = List.copyOf(radarPoints);
            colorOptions = List.copyOf(colorOptions);
            iconOptions = List.copyOf(iconOptions);
            groupOptions = List.copyOf(groupOptions);
            requireStableId(actualPlayerDimensionId, "actualPlayerDimensionId");
            requireFinite(actualPlayerX, "actualPlayerX");
            requireFinite(actualPlayerY, "actualPlayerY");
            requireFinite(actualPlayerZ, "actualPlayerZ");
            requireUnique(dimensions.stream().map(DimensionOption::id).toList(), "dimension id");
        }

        /**
         * Source-compatible constructor for screens and fixtures that do not distinguish the
         * viewed map dimension from the player's authoritative current dimension.
         */
        public WorldMapView(
                long revision,
                Status status,
                Optional<Message> statusMessage,
                String profileId,
                String dimensionId,
                MapLayer layer,
                Viewport viewport,
                double playerX,
                double playerY,
                double playerZ,
                float playerYaw,
                List<DimensionOption> dimensions,
                List<LayerOption> layers,
                List<WaypointView> waypoints,
                List<RadarPoint> radarPoints,
                List<WaypointOption> colorOptions,
                List<WaypointOption> iconOptions,
                List<WaypointOption> groupOptions,
                boolean fairPlay,
                boolean privacyMode,
                boolean playerInViewedDimension,
                boolean canUndoWaypointDelete
        ) {
            this(
                    revision, status, statusMessage, profileId, dimensionId, layer, viewport,
                    playerX, playerY, playerZ, playerYaw, dimensions, layers, waypoints, radarPoints,
                    colorOptions, iconOptions, groupOptions, fairPlay, privacyMode,
                    playerInViewedDimension, canUndoWaypointDelete,
                    dimensionId, playerX, playerY, playerZ
            );
        }
    }

    /**
     * Copies and validates a waypoint view collection once so repeated immutable WorldMapView
     * snapshots can reuse it without another O(n) copy and duplicate-id scan.
     */
    public static List<WaypointView> immutableWaypointViews(List<WaypointView> waypoints) {
        if (waypoints instanceof ValidatedWaypointViews) {
            return waypoints;
        }
        return new ValidatedWaypointViews(waypoints);
    }

    private static final class ValidatedWaypointViews extends AbstractList<WaypointView> implements RandomAccess {
        private final List<WaypointView> values;

        private ValidatedWaypointViews(List<WaypointView> values) {
            this.values = List.copyOf(values);
            requireUnique(this.values.stream().map(WaypointView::id).toList(), "waypoint id");
        }

        @Override
        public WaypointView get(int index) {
            return values.get(index);
        }

        @Override
        public int size() {
            return values.size();
        }
    }

    public enum SettingsCategory {
        GENERAL("screen.minecraft_map.settings.category.general"),
        MINIMAP("screen.minecraft_map.settings.category.minimap"),
        WORLD_MAP("screen.minecraft_map.settings.category.world_map"),
        ENTITY_RADAR("screen.minecraft_map.settings.category.entity_radar"),
        WAYPOINTS("screen.minecraft_map.settings.category.waypoints"),
        PERFORMANCE_STORAGE("screen.minecraft_map.settings.category.performance_storage"),
        CONTROLS("screen.minecraft_map.settings.category.controls"),
        DIAGNOSTICS("screen.minecraft_map.settings.category.diagnostics");

        private final String translationKey;

        SettingsCategory(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    /**
     * Presentation tier for a persisted setting. The tier only controls discoverability in the
     * settings screen; every setting remains in the committed draft for schema compatibility.
     */
    public enum SettingTier {
        BASIC,
        ADVANCED,
        HIDDEN;

        public static SettingTier forSettingId(String settingId) {
            Objects.requireNonNull(settingId, "settingId");
            return switch (settingId) {
                case "general.recovery",
                     "general.fair_play",
                     "general.privacy",
                     "minimap.enabled",
                     "minimap.shape",
                     "minimap.corner",
                     "minimap.size",
                     "minimap.zoom",
                     "minimap.orientation",
                     "radar.enabled",
                     "radar.range",
                     "radar.entity_types",
                     "controls.map_key",
                     "controls.settings_key",
                     "controls.coordinate_manager_key" -> BASIC;
                case "general.server_name",
                     "general.server_address",
                     "minimap.margin",
                     "minimap.gui_scale",
                     "world_map.default_zoom",
                     "world_map.cave_mode",
                     "world_map.slice_follows",
                     "world_map.slice_layer",
                     "performance.active_cache_mib" -> HIDDEN;
                default -> ADVANCED;
            };
        }
    }

    public enum SettingKind {
        TOGGLE,
        CHOICE,
        RANGE,
        SHORTCUT,
        RADAR_FILTER,
        ACTION,
        READ_ONLY
    }

    public sealed interface SettingValue permits ToggleValue, ChoiceValue, RangeValue, ShortcutValue,
            RadarFilterValue, DisplayValue {
    }

    public record ToggleValue(boolean enabled) implements SettingValue {
    }

    public record ChoiceValue(String id) implements SettingValue {
        public ChoiceValue {
            requireStableId(id, "id");
        }
    }

    public record RangeValue(double value) implements SettingValue {
        public RangeValue {
            requireFinite(value, "value");
        }
    }

    /** Stable, non-localized keyboard chord shown and edited by Controls. */
    public record ShortcutValue(String primaryKeyId, List<String> modifierKeyIds) implements SettingValue {
        public ShortcutValue {
            requireStableId(primaryKeyId, "primaryKeyId");
            if (primaryKeyId.length() > 128 || !primaryKeyId.startsWith("key.keyboard.")) {
                throw new IllegalArgumentException("primaryKeyId is not a stable keyboard key");
            }
            modifierKeyIds = List.copyOf(modifierKeyIds);
            if (modifierKeyIds.size() > 8) {
                throw new IllegalArgumentException("modifierKeyIds exceeds 8 entries");
            }
            modifierKeyIds.forEach(key -> requireStableId(key, "modifierKeyId"));
        }
    }

    /** Profile-owned set of stable EntityType registry IDs hidden from radar. */
    public record RadarFilterValue(Set<String> excludedEntityTypeIds) implements SettingValue {
        public RadarFilterValue {
            Objects.requireNonNull(excludedEntityTypeIds, "excludedEntityTypeIds");
            if (excludedEntityTypeIds.size() > 512) {
                throw new IllegalArgumentException("excludedEntityTypeIds exceeds 512 entries");
            }
            for (String entityTypeId : excludedEntityTypeIds) {
                requireStableId(entityTypeId, "entityTypeId");
                if (entityTypeId.length() > 256 || entityTypeId.indexOf(':') <= 0) {
                    throw new IllegalArgumentException("Invalid entityTypeId");
                }
            }
            excludedEntityTypeIds = Set.copyOf(excludedEntityTypeIds);
        }
    }

    public record DisplayValue(String value, boolean translationKey) implements SettingValue {
        public DisplayValue {
            value = Objects.requireNonNull(value, "value");
        }

        public DisplayValue(String value) {
            this(value, false);
        }

        public static DisplayValue translated(String translationKey) {
            requireKey(translationKey, "translationKey");
            return new DisplayValue(translationKey, true);
        }
    }

    public record SettingChoice(String id, String labelKey, boolean enabled) {
        public SettingChoice {
            requireStableId(id, "id");
            requireKey(labelKey, "labelKey");
        }
    }

    public record SettingEntry(
            String id,
            SettingsCategory category,
            String labelKey,
            String descriptionKey,
            SettingKind kind,
            SettingValue committedValue,
            List<SettingChoice> choices,
            double minimum,
            double maximum,
            double step,
            boolean enabled,
            Optional<String> disabledReasonKey
    ) {
        public SettingEntry {
            requireStableId(id, "id");
            Objects.requireNonNull(category, "category");
            requireKey(labelKey, "labelKey");
            requireKey(descriptionKey, "descriptionKey");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(committedValue, "committedValue");
            choices = List.copyOf(choices);
            disabledReasonKey = Objects.requireNonNull(disabledReasonKey, "disabledReasonKey");
            if (kind == SettingKind.RANGE) {
                requireFinite(minimum, "minimum");
                requireFinite(maximum, "maximum");
                requireFinite(step, "step");
                if (maximum < minimum || step <= 0.0D) {
                    throw new IllegalArgumentException("Invalid range for setting " + id);
                }
            }
        }

        public SettingTier tier() {
            return SettingTier.forSettingId(id);
        }
    }

    public record SettingsDraft(Map<String, SettingValue> values) {
        public SettingsDraft {
            values = Map.copyOf(values);
        }

        public static SettingsDraft fromEntries(List<SettingEntry> entries) {
            Map<String, SettingValue> values = new LinkedHashMap<>();
            for (SettingEntry entry : entries) {
                values.put(entry.id(), entry.committedValue());
            }
            return new SettingsDraft(values);
        }

        public SettingValue value(String id, SettingValue fallback) {
            return values.getOrDefault(id, fallback);
        }

        public SettingsDraft with(String id, SettingValue value) {
            Map<String, SettingValue> updated = new LinkedHashMap<>(values);
            updated.put(id, Objects.requireNonNull(value, "value"));
            return new SettingsDraft(updated);
        }
    }

    public enum SettingsSaveDurability {
        COMMITTED,
        JOURNALED_PENDING,
        NOT_RECORDED
    }

    /** Identifies one accepted Apply and the exact immutable draft it owns. */
    public record SettingsSaveOperation(long operationId, SettingsDraft draft) {
        public SettingsSaveOperation {
            if (operationId <= 0L) {
                throw new IllegalArgumentException("operationId must be positive");
            }
            Objects.requireNonNull(draft, "draft");
        }
    }

    /** Immediate response to Apply; an operation is present only when a save was accepted. */
    public record SettingsSaveStart(
            Optional<SettingsSaveOperation> operation,
            ActionResult result
    ) {
        public SettingsSaveStart {
            operation = Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(result, "result");
        }
    }

    /** Final persistence result, permanently bound to its accepted operation and draft. */
    public record SettingsSaveResult(
            SettingsSaveOperation operation,
            SettingsSaveDurability durability,
            ActionResult result
    ) {
        public SettingsSaveResult {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(durability, "durability");
            Objects.requireNonNull(result, "result");
        }
    }

    public record DiagnosticMetric(
            String labelKey,
            String valueKey,
            List<String> valueArguments,
            Status status
    ) {
        public DiagnosticMetric {
            requireKey(labelKey, "labelKey");
            requireKey(valueKey, "valueKey");
            valueArguments = List.copyOf(valueArguments);
            Objects.requireNonNull(status, "status");
        }
    }

    public record SettingsPreview(
            WorldMapView map,
            boolean minimapEnabled,
            boolean circular,
            int opacity,
            boolean showRadar,
            int minimapSize,
            String cornerId,
            int margin,
            double guiScale,
            double blocksPerPixel,
            String orientationLabelKey,
            boolean border,
            boolean showCoordinates,
            boolean showCardinals,
            boolean showBiome,
            boolean showHeight,
            boolean showChunkBoundaries,
            boolean showWaypointDistance
    ) {
        public SettingsPreview {
            Objects.requireNonNull(map, "map");
            opacity = Math.max(0, Math.min(255, opacity));
            minimapSize = Math.max(64, Math.min(256, minimapSize));
            requireStableId(cornerId, "cornerId");
            margin = Math.max(0, Math.min(64, margin));
            if (!Double.isFinite(guiScale) || guiScale < 0.5D || guiScale > 4.0D) {
                throw new IllegalArgumentException("Preview guiScale must be within 0.5..4");
            }
            if (!Double.isFinite(blocksPerPixel) || blocksPerPixel < 1.0 / 16.0 || blocksPerPixel > 4.0) {
                throw new IllegalArgumentException("Preview blocksPerPixel must be within 0.0625..4");
            }
            requireKey(orientationLabelKey, "orientationLabelKey");
        }
    }

    public record SettingsView(
            long revision,
            Status status,
            Optional<Message> statusMessage,
            List<SettingEntry> entries,
            SettingsDraft committedDraft,
            Optional<SettingsSaveOperation> pendingSave,
            List<DiagnosticMetric> diagnostics,
            SettingsPreview preview
    ) {
        public SettingsView {
            Objects.requireNonNull(status, "status");
            statusMessage = Objects.requireNonNull(statusMessage, "statusMessage");
            entries = List.copyOf(entries);
            Objects.requireNonNull(committedDraft, "committedDraft");
            pendingSave = Objects.requireNonNull(pendingSave, "pendingSave");
            diagnostics = List.copyOf(diagnostics);
            Objects.requireNonNull(preview, "preview");
            requireUnique(entries.stream().map(SettingEntry::id).toList(), "setting id");
        }

        public List<SettingEntry> entries(SettingsCategory category) {
            return entries.stream().filter(entry -> entry.category() == category).toList();
        }

        public List<SettingEntry> entries(SettingsCategory category, SettingTier tier) {
            Objects.requireNonNull(tier, "tier");
            return entries.stream()
                    .filter(entry -> entry.category() == category && entry.tier() == tier)
                    .toList();
        }
    }

    private static void requireStableId(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " cannot be blank");
        }
    }

    private static void requireKey(String value, String name) {
        requireStableId(value, name);
        if (value.indexOf(' ') >= 0) {
            throw new IllegalArgumentException(name + " must be a translation key");
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static void requireUnique(List<?> values, String name) {
        if (new HashSet<>(values).size() != values.size()) {
            throw new IllegalArgumentException("Duplicate " + name);
        }
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
