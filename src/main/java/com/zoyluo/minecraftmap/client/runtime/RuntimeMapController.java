package com.zoyluo.minecraftmap.client.runtime;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.client.profile.ProfileUiController;
import com.zoyluo.minecraftmap.client.profile.ProfileUiModel;
import com.zoyluo.minecraftmap.client.render.HudMapState;
import com.zoyluo.minecraftmap.client.render.HudMarker;
import com.zoyluo.minecraftmap.client.render.HudViewProvider;
import com.zoyluo.minecraftmap.client.render.MapTileProvider;
import com.zoyluo.minecraftmap.client.render.WorldWaypointMarker;
import com.zoyluo.minecraftmap.client.render.WorldWaypointProvider;
import com.zoyluo.minecraftmap.client.screen.ProfileManagerScreen;
import com.zoyluo.minecraftmap.client.teleport.WaypointTeleportController;
import com.zoyluo.minecraftmap.client.ui.MapUiController;
import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.config.MinimapShortcutAction;
import com.zoyluo.minecraftmap.config.PerformancePreset;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorCode;
import com.zoyluo.minecraftmap.input.ShortcutAction;
import com.zoyluo.minecraftmap.input.ShortcutBinding;
import com.zoyluo.minecraftmap.input.ShortcutBindings;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.profile.ProfileCatalogEntry;
import com.zoyluo.minecraftmap.profile.RecoveringJsonFile;
import com.zoyluo.minecraftmap.session.MapClientSession;
import com.zoyluo.minecraftmap.session.MapLayerPolicy;
import com.zoyluo.minecraftmap.session.SessionSnapshot;
import com.zoyluo.minecraftmap.waypoint.DeathPoint;
import com.zoyluo.minecraftmap.waypoint.DuplicateWaypointFinder;
import com.zoyluo.minecraftmap.waypoint.Waypoint;
import com.zoyluo.minecraftmap.waypoint.WaypointGroup;
import com.zoyluo.minecraftmap.waypoint.WaypointService;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.option.LanguageOptionsScreen;
import net.minecraft.client.resource.language.I18n;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Client-thread adapter between persistent session services and presentation-only UI/render contracts.
 * It never exposes server addresses, player UUIDs, paths, or persistence exceptions to screens.
 */
public final class RuntimeMapController implements MapUiController, HudViewProvider,
        WorldWaypointProvider, ProfileUiController {
    private static final int VIEWPORT_SAVE_DELAY_TICKS = 20;
    private static final int MAX_HUD_MARKERS = 512;
    private static final int MAX_WORLD_MARKER_CANDIDATES = 256;
    private static final int MAX_COMPLETED_PROFILE_ACTIONS = 8;
    private static final int MAX_COMPLETED_CONFIG_ACTIONS = 8;
    private static final int MAX_COMPLETED_WAYPOINT_MUTATIONS = 16;
    private static final int MAX_FAIR_PLAY_PERSISTENCE_ATTEMPTS = 3;
    private static final int MAX_FAIR_PLAY_RETRY_START_FAILURES = 20;
    private static final double WORLD_MARKER_DISTANCE = 512.0D;
    /** Covers the full diagonal movement inside one X/Y/Z cache cell (sqrt(15^2 * 3) < 26). */
    private static final double SPATIAL_CACHE_PADDING = 32.0D;
    private static final int MAX_KNOWN_DIMENSIONS = 128;
    private static final String DEFAULT_ICON = "minecraft_map:marker";
    private static final String DEFAULT_GROUP = "general";

    private static final String SETTING_FAIR_PLAY = "general.fair_play";
    private static final String SETTING_PRIVACY = "general.privacy";
    private static final String SETTING_REDUCED_MOTION = "general.reduced_motion";
    private static final String SETTING_LANGUAGE = "general.language";
    private static final String SETTING_PROFILES = "general.profiles";
    private static final String SETTING_RECOVERY = "general.recovery";
    private static final String SETTING_SERVER_NAME = "general.server_name";
    private static final String SETTING_SERVER_ADDRESS = "general.server_address";
    private static final String SETTING_MINIMAP_ENABLED = "minimap.enabled";
    private static final String SETTING_MINIMAP_SHAPE = "minimap.shape";
    private static final String SETTING_MINIMAP_CORNER = "minimap.corner";
    private static final String SETTING_MINIMAP_SIZE = "minimap.size";
    private static final String SETTING_MINIMAP_MARGIN = "minimap.margin";
    private static final String SETTING_MINIMAP_ZOOM = "minimap.zoom";
    private static final String SETTING_MINIMAP_ORIENTATION = "minimap.orientation";
    private static final String SETTING_MINIMAP_BORDER = "minimap.border";
    private static final String SETTING_MINIMAP_OPACITY = "minimap.opacity";
    private static final String SETTING_MINIMAP_COORDINATES = "minimap.coordinates";
    private static final String SETTING_MINIMAP_CARDINALS = "minimap.cardinals";
    private static final String SETTING_MINIMAP_BIOME = "minimap.biome";
    private static final String SETTING_MINIMAP_HEIGHT = "minimap.height";
    private static final String SETTING_MINIMAP_CHUNKS = "minimap.chunk_boundaries";
    private static final String SETTING_MINIMAP_WAYPOINT_DISTANCE = "minimap.waypoint_distance";
    private static final String SETTING_MINIMAP_GUI_SCALE = "minimap.gui_scale";
    private static final String SETTING_WORLD_ZOOM = "world_map.default_zoom";
    private static final String SETTING_WORLD_CAVE = "world_map.cave_mode";
    private static final String SETTING_WORLD_SLICE_FOLLOWS = "world_map.slice_follows";
    private static final String SETTING_WORLD_SLICE_LAYER = "world_map.slice_layer";
    private static final String SETTING_RENDERING_MODE = "world_map.rendering_mode";
    private static final String SETTING_RADAR_ENABLED = "radar.enabled";
    private static final String SETTING_RADAR_RANGE = "radar.range";
    private static final String SETTING_RADAR_FILTER = "radar.entity_types";
    private static final String SETTING_WAYPOINT_BEACON = "waypoints.beacon";
    private static final String SETTING_WAYPOINT_EDGE = "waypoints.edge_indicator";
    private static final String SETTING_WAYPOINT_DEFAULT_GROUP = "waypoints.default_group";
    private static final String SETTING_WAYPOINT_DEFAULT_COLOR = "waypoints.default_color";
    private static final String SETTING_WAYPOINT_DEFAULT_ICON = "waypoints.default_icon";
    private static final String SETTING_WAYPOINT_TELEPORT_CONFIRMATION = "waypoints.teleport_confirmation";
    private static final String SETTING_PERFORMANCE_PRESET = "performance.preset";
    private static final String SETTING_DISK_CACHE = "performance.disk_cache_mib";
    private static final String SETTING_ACTIVE_CACHE = "performance.active_cache_mib";
    private static final String SETTING_MAP_KEY = "controls.map_key";
    private static final String SETTING_SETTINGS_KEY = "controls.settings_key";
    private static final String SETTING_COORDINATE_MANAGER_KEY = "controls.coordinate_manager_key";
    private static final String SETTING_MINIMAP_ZOOM_IN_KEY = "controls.minimap_zoom_in";
    private static final String SETTING_MINIMAP_ZOOM_OUT_KEY = "controls.minimap_zoom_out";
    private static final String SETTING_MINIMAP_FRAME_GROW_KEY = "controls.minimap_frame_grow";
    private static final String SETTING_MINIMAP_FRAME_SHRINK_KEY = "controls.minimap_frame_shrink";

    private final MinecraftClient client;
    private final MapClientSession session;
    private final ClientSessionEventBridge sessionEvents;
    private final Runnable recoveryConfirmation;
    private final WaypointTeleportController teleport = new WaypointTeleportController();
    private final Map<String, MapUiModel.Viewport> viewports = new HashMap<>();
    private final Map<String, MapLayer> viewedLayers = new HashMap<>();
    private final LinkedHashSet<String> knownDimensions = new LinkedHashSet<>();
    private MapUiModel.SettingsDraft previewDraft;
    private MapUiModel.CoordinateManagerSessionState coordinateManagerSessionState =
            MapUiModel.CoordinateManagerSessionState.defaults();
    private final LinkedHashMap<String, PendingViewport> pendingViewports = new LinkedHashMap<>();
    private PendingViewportSave pendingViewportSave;
    private MapConfig.MinimapSettings queuedMinimapShortcut;
    private PendingMinimapShortcutSave pendingMinimapShortcutSave;
    private PendingRulesWarningSave pendingRulesWarningSave;
    private boolean rulesWarningSaveQueued;
    private boolean rulesWarningSuppressedForSession;
    private int viewportSaveTicks;
    private boolean waypointUndoAvailable;
    private String viewedDimension;
    private String observedProfileId;
    private String observedActiveDimension;
    private long observedWaypointRevision = Long.MIN_VALUE;
    private long spatialWaypointRevision = Long.MIN_VALUE;
    private String spatialDimension;
    private int spatialPlayerChunkX = Integer.MIN_VALUE;
    private int spatialPlayerChunkZ = Integer.MIN_VALUE;
    private List<SpatialMarker> spatialMarkers = List.of();
    private List<SpatialMarker> worldSpatialMarkers = List.of();
    private List<HudMarker> cachedHudMarkers = List.of();
    private List<WorldWaypointMarker> cachedWorldMarkers = List.of();
    private WaypointViewCacheKey waypointViewCacheKey;
    private List<MapUiModel.WaypointView> cachedWaypointViews = MapUiModel.immutableWaypointViews(List.of());
    private long worldSpatialWaypointRevision = Long.MIN_VALUE;
    private String worldSpatialDimension;
    private int worldPlayerChunkX = Integer.MIN_VALUE;
    private int worldPlayerSectionY = Integer.MIN_VALUE;
    private int worldPlayerChunkZ = Integer.MIN_VALUE;
    private long nextSettingsOperationId = 1L;
    private long nextConfigActionOperationId = 1L;
    private PendingSettingsSave pendingSettingsSave;
    private MapUiModel.SettingsSaveResult completedSettingsSave;
    private PendingConfigAction pendingConfigAction;
    private final LinkedHashMap<Long, MapUiModel.ConfigActionResult> completedConfigActions = new LinkedHashMap<>();
    private long nextWaypointMutationOperationId = 1L;
    private PendingWaypointMutation pendingWaypointMutation;
    private final LinkedHashMap<Long, MapUiModel.WaypointMutationResult> completedWaypointMutations =
            new LinkedHashMap<>();
    private PendingProfileAction pendingProfileAction;
    private final LinkedHashMap<Long, ProfileUiModel.ActionCompletion> completedProfileActions = new LinkedHashMap<>();

    public RuntimeMapController(
            MinecraftClient client,
            ClientSessionEventBridge sessionEvents,
            Runnable recoveryConfirmation
    ) {
        this.client = Objects.requireNonNull(client, "client");
        this.sessionEvents = Objects.requireNonNull(sessionEvents, "sessionEvents");
        this.session = sessionEvents.session();
        this.recoveryConfirmation = Objects.requireNonNull(recoveryConfirmation, "recoveryConfirmation");
    }

    /** Flushes the latest coalesced viewport after the player stops panning. */
    public void tick() {
        requireClientThread();
        processProfileActionCompletion();
        processSettingsSaveCompletion();
        processConfigActionCompletion();
        processWaypointMutationCompletion();
        processViewportSaveCompletion();
        processMinimapShortcutSaveCompletion();
        processRulesWarningSaveCompletion();
        if (!session.isOpen()) {
            queuedMinimapShortcut = null;
            pendingMinimapShortcutSave = null;
            clearSpatialMarkerCache();
            return;
        }
        SessionSnapshot snapshot = session.snapshot();
        observeContext(snapshot, snapshot.config());
        refreshSpatialMarkerCache(snapshot);
        tryStartQueuedRulesWarningSave();
        tryStartQueuedMinimapShortcutSave();
        if (queuedMinimapShortcut != null || pendingSettingsSave != null || pendingConfigAction != null || pendingViewportSave != null
                || pendingMinimapShortcutSave != null
                || pendingRulesWarningSave != null
                || session.profileActionPending()) {
            return;
        }
        if (pendingViewports.isEmpty()) {
            return;
        }
        if (++viewportSaveTicks < VIEWPORT_SAVE_DELAY_TICKS) {
            return;
        }
        List<PendingViewport> saving = List.copyOf(pendingViewports.values());
        viewportSaveTicks = 0;
        try {
            MapConfig previous = session.snapshot().config();
            MapClientSession.ConfigUpdate update = session.updateConfigWithReceipt(config -> {
                MapConfig updated = config;
                for (PendingViewport pending : saving) {
                    updated = withDimensionView(updated, pending);
                }
                return updated;
            });
            for (PendingViewport pending : saving) {
                pendingViewports.remove(pending.dimensionId(), pending);
            }
            pendingViewportSave = new PendingViewportSave(
                    previous,
                    update.config(),
                    saving,
                    update.persisted()
            );
        } catch (RuntimeException ignored) {
            // Diagnostics owns the stable failure state. A later tick retries the bounded latest values.
        }
    }

    private void processViewportSaveCompletion() {
        PendingViewportSave pending = pendingViewportSave;
        if (pending == null) {
            return;
        }
        if (!session.isOpen()) {
            pendingViewportSave = null;
            return;
        }
        if (!pending.persisted().isDone()) {
            return;
        }
        MapClientSession.ConfigPersistence persisted;
        try {
            persisted = pending.persisted().join();
        } catch (CompletionException failure) {
            persisted = MapClientSession.ConfigPersistence.NOT_RECORDED;
        }
        switch (persisted) {
            case COMMITTED, JOURNALED_PENDING -> pendingViewportSave = null;
            case NOT_RECORDED -> {
                if (!session.restoreConfigAfterFailedPersistence(pending.applied(), pending.previous())) {
                    // The receipt can complete immediately before the writer publishes idle.
                    return;
                }
                pendingViewportSave = null;
                // Keep viewport changes made while the failed write was in flight; only restore
                // an older coalesced value when that dimension has no newer pending value.
                for (PendingViewport saving : pending.saving()) {
                    pendingViewports.putIfAbsent(saving.dimensionId(), saving);
                }
                viewportSaveTicks = 0;
            }
        }
    }

    private void tryStartQueuedMinimapShortcutSave() {
        MapConfig.MinimapSettings target = queuedMinimapShortcut;
        if (target == null || pendingMinimapShortcutSave != null
                || configMutationPending() || writeUnavailable().isPresent()) {
            return;
        }
        MapConfig previous = session.snapshot().config();
        if (previous.minimap().equals(target)) {
            queuedMinimapShortcut = null;
            return;
        }
        try {
            MapClientSession.ConfigUpdate update = session.updateConfigWithReceipt(config -> config.withMinimap(target));
            queuedMinimapShortcut = null;
            pendingMinimapShortcutSave = new PendingMinimapShortcutSave(
                    previous,
                    update.config(),
                    target,
                    update.persisted()
            );
        } catch (RuntimeException ignored) {
            // Another durable config operation can own the gate briefly; retain the latest target.
        }
    }

    private void processMinimapShortcutSaveCompletion() {
        PendingMinimapShortcutSave pending = pendingMinimapShortcutSave;
        if (pending == null) {
            return;
        }
        if (!session.isOpen()) {
            pendingMinimapShortcutSave = null;
            queuedMinimapShortcut = null;
            return;
        }
        if (!pending.persisted().isDone()) {
            return;
        }
        MapClientSession.ConfigPersistence persisted;
        try {
            persisted = pending.persisted().join();
        } catch (CompletionException failure) {
            persisted = MapClientSession.ConfigPersistence.NOT_RECORDED;
        }
        switch (persisted) {
            case COMMITTED, JOURNALED_PENDING -> pendingMinimapShortcutSave = null;
            case NOT_RECORDED -> {
                if (!session.restoreConfigAfterFailedPersistence(pending.applied(), pending.previous())) {
                    return;
                }
                pendingMinimapShortcutSave = null;
                if (queuedMinimapShortcut == null) {
                    queuedMinimapShortcut = pending.target();
                }
            }
        }
    }

    public void resetTransientState() {
        requireClientThread();
        resetMapTransientState();
        queuedMinimapShortcut = null;
        pendingMinimapShortcutSave = null;
        pendingProfileAction = null;
        completedProfileActions.clear();
    }

    /** Queues one bounded HUD adjustment and persists the latest target without blocking input. */
    public void adjustMinimap(MinimapShortcutAction action) {
        requireClientThread();
        Objects.requireNonNull(action, "action");
        if (writeUnavailable().isPresent()) {
            return;
        }
        MapConfig.MinimapSettings current = queuedMinimapShortcut == null
                ? session.snapshot().config().minimap()
                : queuedMinimapShortcut;
        MapConfig.MinimapSettings updated = action.apply(current);
        if (!updated.equals(current)) {
            queuedMinimapShortcut = updated;
        }
    }

    private void resetMapTransientState() {
        previewDraft = null;
        coordinateManagerSessionState = MapUiModel.CoordinateManagerSessionState.defaults();
        pendingSettingsSave = null;
        completedSettingsSave = null;
        pendingConfigAction = null;
        completedConfigActions.clear();
        failPendingWaypointMutationForContextLoss();
        pendingViewports.clear();
        pendingViewportSave = null;
        pendingRulesWarningSave = null;
        rulesWarningSaveQueued = false;
        rulesWarningSuppressedForSession = false;
        viewportSaveTicks = 0;
        viewports.clear();
        viewedLayers.clear();
        knownDimensions.clear();
        viewedDimension = null;
        observedProfileId = null;
        observedActiveDimension = null;
        observedWaypointRevision = Long.MIN_VALUE;
        waypointViewCacheKey = null;
        cachedWaypointViews = MapUiModel.immutableWaypointViews(List.of());
        clearSpatialMarkerCache();
        waypointUndoAvailable = false;
    }

    public MapClientSession session() {
        return session;
    }

    @Override
    public MapUiModel.WorldMapView worldMapView() {
        requireClientThread();
        SessionSnapshot snapshot = session.snapshot();
        return worldMapView(snapshot, snapshot.config());
    }

    @Override
    public MapUiModel.CoordinateManagerSessionState coordinateManagerSessionState() {
        requireClientThread();
        return coordinateManagerSessionState;
    }

    @Override
    public void updateCoordinateManagerSessionState(MapUiModel.CoordinateManagerSessionState state) {
        requireClientThread();
        coordinateManagerSessionState = Objects.requireNonNull(state, "state");
    }

    @Override
    public MapUiModel.SettingsView settingsView() {
        requireClientThread();
        SessionSnapshot snapshot = session.snapshot();
        MapConfig committed = effectiveConfig(snapshot.config());
        List<MapUiModel.SettingEntry> entries = settingEntries(committed, snapshot);
        MapUiModel.SettingsDraft committedDraft = MapUiModel.SettingsDraft.fromEntries(entries);
        MapConfig preview = previewDraft == null ? committed : configFromDraft(previewDraft, committed);
        return new MapUiModel.SettingsView(
                revision(snapshot),
                presentationStatus(snapshot),
                statusMessage(snapshot),
                entries,
                committedDraft,
                Optional.ofNullable(pendingSettingsSave).map(PendingSettingsSave::operation),
                diagnostics(snapshot),
                new MapUiModel.SettingsPreview(
                        settingsPreviewMapView(snapshot, preview),
                        preview.minimap().enabled(),
                        preview.minimap().shape() == MapConfig.MinimapShape.CIRCLE,
                        opacity(preview.minimap().opacity()),
                        preview.entityRadarEnabled() && !preview.fairPlayMode(),
                        preview.minimap().size(),
                        preview.minimap().corner().serializedName(),
                        preview.minimap().margin(),
                        preview.minimap().guiScale(),
                        1.0D / preview.minimap().zoom(),
                        "screen.minecraft_map.setting.minimap.orientation.choice."
                                + preview.minimap().orientation().serializedName(),
                        preview.minimap().border(),
                        preview.minimap().showCoordinates(),
                        preview.minimap().showCardinals(),
                        preview.minimap().showBiome(),
                        preview.minimap().showHeight(),
                        preview.minimap().showChunkBoundaries(),
                        preview.minimap().showWaypointDistance()
                )
        );
    }

    @Override
    public MapTileProvider tileProvider() {
        return this;
    }

    @Override
    public MapUiModel.TerrainDetails terrainAt(
            String dimensionId,
            MapLayer layer,
            int blockX,
            int blockZ
    ) {
        requireClientThread();
        SessionSnapshot snapshot = session.snapshot();
        if (!snapshot.active() || snapshot.profileId().isEmpty()) {
            return MapUiModel.TerrainDetails.empty(blockX, blockZ);
        }
        MapTileKey key = MapTileKey.forBlock(snapshot.profileId().orElseThrow(), dimensionId, layer, blockX, blockZ);
        Optional<MapTileSnapshot> tile = active(key);
        if (tile.isEmpty()) {
            request(key);
            return MapUiModel.TerrainDetails.empty(blockX, blockZ);
        }
        MapSample sample = tile.orElseThrow().sample(key.localX(blockX), key.localZ(blockZ));
        if (!sample.explored()) {
            return MapUiModel.TerrainDetails.empty(blockX, blockZ);
        }
        return new MapUiModel.TerrainDetails(
                MapUiModel.Status.READY,
                blockX,
                blockZ,
                sample.height(),
                sample.biomeId(),
                sample.blockId(),
                Optional.empty()
        );
    }

    @Override
    public void viewportChanged(
            String dimensionId,
            MapLayer layer,
            MapUiModel.Viewport viewport
    ) {
        requireClientThread();
        if (writeUnavailable().isPresent()) {
            return;
        }
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(viewport, "viewport");
        viewports.put(viewportKey(dimensionId, layer), viewport);
        pendingViewports.put(dimensionId, new PendingViewport(dimensionId, layer, viewport));
        viewportSaveTicks = 0;
    }

    @Override
    public MapUiModel.ActionResult selectDimension(String dimensionId) {
        requireClientThread();
        if (!session.isOpen()) {
            return disabled("screen.minecraft_map.action.disabled.disconnected");
        }
        SessionSnapshot snapshot = session.snapshot();
        boolean known = dimensionId.equals(MapLayerPolicy.OVERWORLD)
                || dimensionId.equals(MapLayerPolicy.NETHER)
                || dimensionId.equals(MapLayerPolicy.END)
                || knownDimensions.contains(dimensionId)
                || snapshot.config().worldMap().dimensionViews().containsKey(dimensionId)
                || snapshot.dimensionId().filter(dimensionId::equals).isPresent();
        if (known) {
            viewedDimension = dimensionId;
            return success("screen.minecraft_map.success.dimension_selected");
        }
        return disabled("screen.minecraft_map.dimension.disabled.unknown");
    }

    @Override
    public MapUiModel.ActionResult selectLayer(MapUiModel.LayerSelection selection) {
        return startLayerSelection(selection).result();
    }

    @Override
    public MapUiModel.ConfigActionStart startLayerSelection(MapUiModel.LayerSelection selection) {
        requireClientThread();
        Objects.requireNonNull(selection, "selection");
        return configActionRejected(disabled("screen.minecraft_map.layer.disabled.automatic"));
    }

    @Override
    public Optional<MapUiModel.ConfigActionResult> peekConfigActionResult(long operationId) {
        requireClientThread();
        return Optional.ofNullable(completedConfigActions.get(operationId));
    }

    @Override
    public Optional<MapUiModel.ConfigActionResult> consumeConfigActionResult(long operationId) {
        requireClientThread();
        return Optional.ofNullable(completedConfigActions.remove(operationId));
    }

    @Override
    public MapUiModel.WaypointMutationStart startCreateWaypoint(MapUiModel.WaypointDraft draft) {
        requireClientThread();
        Objects.requireNonNull(draft, "draft");
        if (draft.name().isBlank()) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_name_required"));
        }
        if (draft.deathPoint()) {
            return waypointMutationRejected(disabled("screen.minecraft_map.action.disabled.death_read_only"));
        }
        try {
            Waypoint created = Waypoint.create(
                    draft.name(),
                    draft.colorArgb() & 0x00FFFFFF,
                    draft.iconId(),
                    draft.groupId(),
                    draft.dimensionId(),
                    draft.x(),
                    draft.y(),
                    draft.z()
            ).withVisible(draft.visible()).withFavorite(draft.favorite());
            return startWaypointMutation(
                    MapUiModel.WaypointMutationKind.CREATE,
                    service -> service.putResolvingGroup(created),
                    () -> success("screen.minecraft_map.success.waypoint_created"),
                    () -> disabled("screen.minecraft_map.action.disabled.no_changes")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    @Override
    public MapUiModel.WaypointMutationStart startUpdateWaypoint(MapUiModel.WaypointDraft draft) {
        requireClientThread();
        Objects.requireNonNull(draft, "draft");
        if (draft.name().isBlank()) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_name_required"));
        }
        try {
            SessionSnapshot snapshot = session.snapshot();
            if (draft.deathPoint()) {
                return startWaypointMutation(
                        MapUiModel.WaypointMutationKind.UPDATE,
                        service -> service.convertLatestDeath(
                                draft.name(), draft.colorArgb() & 0x00FFFFFF,
                                draft.iconId(), draft.groupId()
                        ),
                        () -> success("screen.minecraft_map.success.death_converted"),
                        () -> disabled("screen.minecraft_map.action.disabled.no_changes")
                );
            }
            UUID id = draft.id().orElseThrow();
            Waypoint existing = snapshot.waypoints().stream()
                    .filter(waypoint -> waypoint.id().equals(id))
                    .findFirst()
                    .orElseThrow();
            Waypoint updated = new Waypoint(
                    existing.id(),
                    draft.name(),
                    draft.colorArgb() & 0x00FFFFFF,
                    draft.iconId(),
                    draft.groupId(),
                    draft.dimensionId(),
                    draft.x(),
                    draft.y(),
                    draft.z(),
                    draft.visible(),
                    draft.favorite(),
                    existing.createdAtEpochMillis()
            );
            return startWaypointMutation(
                    MapUiModel.WaypointMutationKind.UPDATE,
                    service -> service.putResolvingGroup(updated),
                    () -> success("screen.minecraft_map.success.waypoint_updated"),
                    () -> disabled("screen.minecraft_map.action.disabled.no_changes")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    @Override
    public MapUiModel.WaypointMutationStart startSetWaypointsVisible(
            Set<UUID> waypointIds,
            boolean visible
    ) {
        return batchWaypointMutation(
                MapUiModel.WaypointMutationKind.VISIBILITY,
                waypointIds,
                (service, ids) -> service.batchSetVisible(ids, visible),
                "screen.minecraft_map.success.waypoints_visibility"
        );
    }

    @Override
    public MapUiModel.WaypointMutationStart startSetWaypointsGroup(
            Set<UUID> waypointIds,
            String groupId
    ) {
        Objects.requireNonNull(groupId, "groupId");
        return batchWaypointMutation(
                MapUiModel.WaypointMutationKind.GROUP,
                waypointIds,
                (service, ids) -> service.batchSetGroup(ids, groupId),
                "screen.minecraft_map.success.waypoints_group_changed"
        );
    }

    @Override
    public MapUiModel.WaypointMutationStart startSetWaypointsColor(
            Set<UUID> waypointIds,
            int colorArgb
    ) {
        return batchWaypointMutation(
                MapUiModel.WaypointMutationKind.COLOR,
                waypointIds,
                (service, ids) -> service.batchSetColor(ids, colorArgb & 0x00FFFFFF),
                "screen.minecraft_map.success.waypoints_color_changed"
        );
    }

    @Override
    public MapUiModel.WaypointMutationStart startSetWaypointsFavorite(
            Set<UUID> waypointIds,
            boolean favorite
    ) {
        return batchWaypointMutation(
                MapUiModel.WaypointMutationKind.FAVORITE,
                waypointIds,
                (service, ids) -> service.batchSetFavorite(ids, favorite),
                favorite
                        ? "screen.minecraft_map.success.waypoints_favorited"
                        : "screen.minecraft_map.success.waypoints_unfavorited"
        );
    }

    private MapUiModel.WaypointMutationStart batchWaypointMutation(
            MapUiModel.WaypointMutationKind kind,
            Set<UUID> waypointIds,
            WaypointBatchMutation mutation,
            String successKey
    ) {
        requireClientThread();
        Objects.requireNonNull(waypointIds, "waypointIds");
        Objects.requireNonNull(mutation, "mutation");
        Optional<MapUiModel.ActionResult> unavailable = writeUnavailable();
        if (unavailable.isPresent()) {
            return waypointMutationRejected(unavailable.orElseThrow());
        }
        SessionSnapshot snapshot = session.snapshot();
        boolean selectedDeath = snapshot.latestDeath()
                .map(death -> waypointIds.contains(deathId(snapshot, death)))
                .orElse(false);
        if (selectedDeath) {
            return waypointMutationRejected(disabled("screen.minecraft_map.action.disabled.death_read_only"));
        }
        Set<UUID> normalIds = normalWaypointIds(waypointIds, snapshot);
        if (normalIds.isEmpty()) {
            return waypointMutationRejected(disabled(
                    "screen.minecraft_map.action.disabled.no_waypoint_selection"
            ));
        }
        try {
            final int[] changed = {0};
            return startWaypointMutation(
                    kind,
                    service -> changed[0] = mutation.apply(service, normalIds),
                    () -> success(successKey, changed[0]),
                    () -> disabled("screen.minecraft_map.action.disabled.no_changes")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    @Override
    public MapUiModel.WaypointMutationStart startDeleteWaypointGroup(String groupId) {
        requireClientThread();
        Objects.requireNonNull(groupId, "groupId");
        try {
            final int[] changed = {0};
            return startWaypointMutation(
                    MapUiModel.WaypointMutationKind.DELETE_GROUP,
                    service -> changed[0] = service.deleteGroup(groupId),
                    () -> success("screen.minecraft_map.success.waypoint_group_deleted"),
                    () -> disabled("screen.minecraft_map.action.disabled.group_not_deletable")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    @Override
    public MapUiModel.WaypointMutationStart startRenameWaypointGroup(
            String groupId,
            String displayName
    ) {
        requireClientThread();
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(displayName, "displayName");
        try {
            return startWaypointMutation(
                    MapUiModel.WaypointMutationKind.RENAME_GROUP,
                    service -> service.renameGroup(groupId, displayName),
                    () -> success("screen.minecraft_map.success.waypoint_group_renamed"),
                    () -> disabled("screen.minecraft_map.action.disabled.no_changes")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    @Override
    public Optional<UUID> findDuplicateWaypoint(
            String dimensionId,
            double x,
            double y,
            double z,
            Optional<UUID> excludedWaypointId
    ) {
        requireClientThread();
        Objects.requireNonNull(excludedWaypointId, "excludedWaypointId");
        if (!session.isOpen()) {
            return Optional.empty();
        }
        return DuplicateWaypointFinder.findDuplicate(
                session.snapshot().waypoints(),
                dimensionId,
                x,
                y,
                z,
                excludedWaypointId.orElse(null)
        ).map(match -> match.waypoint().id());
    }

    @Override
    public MapUiModel.WaypointMutationStart startDeleteWaypoints(
            Set<UUID> waypointIds,
            boolean includeDeathPoint
    ) {
        requireClientThread();
        Objects.requireNonNull(waypointIds, "waypointIds");
        Optional<MapUiModel.ActionResult> unavailable = writeUnavailable();
        if (unavailable.isPresent()) {
            return waypointMutationRejected(unavailable.orElseThrow());
        }
        SessionSnapshot snapshot = session.snapshot();
        Set<UUID> normalIds = normalWaypointIds(waypointIds, snapshot);
        boolean selectedDeath = snapshot.latestDeath()
                .map(death -> waypointIds.contains(deathId(snapshot, death)))
                .orElse(false);
        if (selectedDeath && !includeDeathPoint) {
            return waypointMutationRejected(disabled("screen.minecraft_map.action.disabled.death_read_only"));
        }
        if (normalIds.isEmpty() && !(includeDeathPoint && selectedDeath)) {
            return waypointMutationRejected(disabled(
                    "screen.minecraft_map.action.disabled.no_waypoint_selection"
            ));
        }
        try {
            final int[] changed = {0};
            return startWaypointMutation(
                    MapUiModel.WaypointMutationKind.DELETE,
                    service -> changed[0] = service.batchDelete(
                            normalIds,
                            includeDeathPoint && selectedDeath
                    ),
                    () -> success("screen.minecraft_map.success.waypoints_deleted"),
                    () -> disabled("screen.minecraft_map.action.disabled.no_changes")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    @Override
    public MapUiModel.WaypointMutationStart startUndoLastWaypointDelete() {
        requireClientThread();
        final boolean[] restored = {false};
        try {
            return startWaypointMutation(
                    MapUiModel.WaypointMutationKind.UNDO_DELETE,
                    service -> restored[0] = service.undoLastBatch(),
                    () -> success("screen.minecraft_map.success.waypoint_batch_undone"),
                    () -> disabled("screen.minecraft_map.action.disabled.no_undo")
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    private MapUiModel.WaypointMutationStart startWaypointMutation(
            MapUiModel.WaypointMutationKind kind,
            Consumer<WaypointService> mutation,
            Supplier<MapUiModel.ActionResult> committedResult,
            Supplier<MapUiModel.ActionResult> noChangeResult
    ) {
        requireClientThread();
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(committedResult, "committedResult");
        Objects.requireNonNull(noChangeResult, "noChangeResult");
        Optional<MapUiModel.ActionResult> unavailable = writeUnavailable();
        if (unavailable.isPresent()) {
            return waypointMutationRejected(unavailable.orElseThrow());
        }
        if (pendingWaypointMutation != null || session.waypointMutationPending()) {
            return waypointMutationRejected(waypointMutationSavingResult());
        }
        try {
            MapClientSession.WaypointUpdate update = session.mutateWaypointsWithReceipt(mutation);
            if (update.previous().equals(update.applied())) {
                return waypointMutationRejected(noChangeResult.get());
            }
            MapUiModel.WaypointMutationOperation operation = newWaypointMutationOperation(kind);
            pendingWaypointMutation = new PendingWaypointMutation(
                    operation,
                    update,
                    committedResult.get()
            );
            waypointUndoAvailable = update.appliedUndoAvailable();
            return new MapUiModel.WaypointMutationStart(
                    Optional.of(operation),
                    waypointMutationSavingResult()
            );
        } catch (RuntimeException failure) {
            return waypointMutationRejected(error("screen.minecraft_map.error.waypoint_save"));
        }
    }

    private void processWaypointMutationCompletion() {
        PendingWaypointMutation pending = pendingWaypointMutation;
        if (pending == null) {
            return;
        }
        if (!session.isOpen()) {
            failPendingWaypointMutationForContextLoss();
            return;
        }
        if (!pending.update().persisted().isDone()) {
            return;
        }
        MapClientSession.WaypointPersistence persistence;
        try {
            persistence = pending.update().persisted().join();
        } catch (CompletionException failure) {
            persistence = MapClientSession.WaypointPersistence.NOT_RECORDED;
        }
        if (persistence == MapClientSession.WaypointPersistence.COMMITTED) {
            pendingWaypointMutation = null;
            rememberWaypointMutationResult(new MapUiModel.WaypointMutationResult(
                    pending.operation(),
                    MapUiModel.WaypointMutationDurability.COMMITTED,
                    pending.committedResult()
            ));
            return;
        }
        if (!session.restoreWaypointsAfterFailedPersistence(pending.update())) {
            // The receipt can complete immediately before the client-thread gate publishes
            // ROLLBACK_REQUIRED and before the writer publishes idle. Retry next tick.
            return;
        }
        pendingWaypointMutation = null;
        waypointUndoAvailable = pending.update().previousUndoAvailable();
        rememberWaypointMutationResult(new MapUiModel.WaypointMutationResult(
                pending.operation(),
                MapUiModel.WaypointMutationDurability.NOT_RECORDED,
                error("screen.minecraft_map.error.waypoint_save")
        ));
    }

    private void rememberWaypointMutationResult(MapUiModel.WaypointMutationResult completion) {
        while (completedWaypointMutations.size() >= MAX_COMPLETED_WAYPOINT_MUTATIONS) {
            completedWaypointMutations.remove(completedWaypointMutations.keySet().iterator().next());
        }
        completedWaypointMutations.put(completion.operation().operationId(), completion);
    }

    private void failPendingWaypointMutationForContextLoss() {
        PendingWaypointMutation pending = pendingWaypointMutation;
        if (pending == null) {
            return;
        }
        pendingWaypointMutation = null;
        waypointUndoAvailable = false;
        rememberWaypointMutationResult(new MapUiModel.WaypointMutationResult(
                pending.operation(),
                MapUiModel.WaypointMutationDurability.CANCELLED,
                error("screen.minecraft_map.error.waypoint_save")
        ));
    }

    private MapUiModel.WaypointMutationOperation newWaypointMutationOperation(
            MapUiModel.WaypointMutationKind kind
    ) {
        long operationId = nextWaypointMutationOperationId;
        nextWaypointMutationOperationId = operationId == Long.MAX_VALUE ? 1L : operationId + 1L;
        return new MapUiModel.WaypointMutationOperation(operationId, kind);
    }

    private static MapUiModel.WaypointMutationStart waypointMutationRejected(
            MapUiModel.ActionResult result
    ) {
        return new MapUiModel.WaypointMutationStart(Optional.empty(), result);
    }

    private static MapUiModel.ActionResult waypointMutationSavingResult() {
        return MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving");
    }

    @Override
    public Optional<MapUiModel.WaypointMutationResult> peekWaypointMutationResult(long operationId) {
        requireClientThread();
        return Optional.ofNullable(completedWaypointMutations.get(operationId));
    }

    @Override
    public Optional<MapUiModel.WaypointMutationResult> consumeWaypointMutationResult(long operationId) {
        requireClientThread();
        return consumeOwnedWaypointMutationResult(completedWaypointMutations, operationId);
    }

    static Optional<MapUiModel.WaypointMutationResult> consumeOwnedWaypointMutationResult(
            Map<Long, MapUiModel.WaypointMutationResult> results,
            long operationId
    ) {
        Objects.requireNonNull(results, "results");
        return Optional.ofNullable(results.remove(operationId));
    }

    @Override
    public void waypointPanelClosed() {
        PendingWaypointMutation pending = pendingWaypointMutation;
        if (pending != null) {
            pending.update().clearPanelUndo();
        }
        if (session.isOpen()) {
            session.clearWaypointUndo();
        }
        waypointUndoAvailable = false;
    }

    @Override
    public MapUiModel.ActionResult teleportToWaypoint(UUID waypointId) {
        requireClientThread();
        if (!session.isOpen()) {
            return disabled("screen.minecraft_map.action.disabled.disconnected");
        }
        SessionSnapshot snapshot = session.snapshot();
        Waypoint waypoint = snapshot.waypoints().stream()
                .filter(candidate -> candidate.id().equals(waypointId))
                .findFirst()
                .orElseGet(() -> snapshot.latestDeath()
                        .filter(death -> deathId(snapshot, death).equals(waypointId))
                        .map(RuntimeMapController::deathAsWaypoint)
                        .orElse(null));
        if (waypoint == null) {
            return error("screen.minecraft_map.error.waypoint_missing");
        }
        WaypointTeleportController.Availability availability = teleport.teleport(
                client,
                waypoint,
                snapshot.config().fairPlayMode()
        );
        return availability == WaypointTeleportController.Availability.AVAILABLE
                ? success("screen.minecraft_map.success.teleport_sent")
                : disabled(availability.translationKey());
    }

    @Override
    public MapUiModel.ActionResult teleportToCoordinates(
            String dimensionId,
            double x,
            double y,
            double z
    ) {
        requireClientThread();
        if (!session.isOpen()) {
            return disabled("screen.minecraft_map.action.disabled.disconnected");
        }
        WaypointTeleportController.Availability availability = teleport.teleport(
                client,
                dimensionId,
                x,
                y,
                z,
                session.snapshot().config().fairPlayMode()
        );
        return availability == WaypointTeleportController.Availability.AVAILABLE
                ? success("screen.minecraft_map.success.teleport_sent")
                : disabled(availability.translationKey());
    }

    @Override
    public Optional<String> coordinateTeleportDisabledReason(
            String dimensionId,
            double x,
            double y,
            double z
    ) {
        requireClientThread();
        if (!session.isOpen()) {
            return Optional.of("screen.minecraft_map.teleport.disabled.disconnected");
        }
        WaypointTeleportController.Availability availability = teleport.availability(
                client,
                dimensionId,
                x,
                y,
                z,
                session.snapshot().config().fairPlayMode()
        );
        return availability == WaypointTeleportController.Availability.AVAILABLE
                ? Optional.empty()
                : Optional.of(availability.translationKey());
    }

    @Override
    public MapUiModel.ActionResult previewSettings(MapUiModel.SettingsDraft draft) {
        requireClientThread();
        Optional<MapUiModel.ActionResult> unavailable = writeUnavailable();
        if (unavailable.isPresent()) {
            return unavailable.orElseThrow();
        }
        if (pendingSettingsSave != null) {
            return savingSettingsResult();
        }
        if (recoveryRequired()) {
            return disabled("screen.minecraft_map.setting.disabled.recovery_required");
        }
        try {
            configFromDraft(draft, session.snapshot().config());
            previewDraft = draft;
            return success("screen.minecraft_map.success.settings_previewed");
        } catch (RuntimeException failure) {
            return error("screen.minecraft_map.error.settings_invalid");
        }
    }

    @Override
    public MapUiModel.SettingsSaveStart applySettings(MapUiModel.SettingsDraft draft) {
        requireClientThread();
        Optional<MapUiModel.ActionResult> unavailable = writeUnavailable();
        if (unavailable.isPresent()) {
            return settingsSaveRejected(unavailable.orElseThrow());
        }
        if (pendingSettingsSave != null) {
            Optional<MapUiModel.SettingsSaveOperation> matchingOperation = pendingSettingsSave.operation().draft().equals(draft)
                    ? Optional.of(pendingSettingsSave.operation())
                    : Optional.empty();
            return new MapUiModel.SettingsSaveStart(matchingOperation, savingSettingsResult());
        }
        if (configMutationPending()) {
            return settingsSaveRejected(savingSettingsResult());
        }
        if (completedSettingsSave != null) {
            // Preserve the completed result for its operation owner; a later draft must not
            // mistake an earlier SUCCESS receipt for its own synchronous save.
            return settingsSaveRejected(savingSettingsResult());
        }
        if (recoveryRequired()) {
            return settingsSaveRejected(disabled("screen.minecraft_map.setting.disabled.recovery_required"));
        }
        try {
            MapConfig current = session.snapshot().config();
            MapConfig next = configFromDraft(draft, current);
            MapClientSession.ConfigUpdate update = session.updateConfigWithReceipt(ignored -> next);
            MapUiModel.SettingsSaveOperation operation = newSettingsSaveOperation(draft);
            pendingSettingsSave = new PendingSettingsSave(
                    operation,
                    current,
                    update.config(),
                    update.persisted()
            );
            return new MapUiModel.SettingsSaveStart(Optional.of(operation), savingSettingsResult());
        } catch (RuntimeException failure) {
            return settingsSaveRejected(error("screen.minecraft_map.error.settings_save"));
        }
    }

    @Override
    public Optional<MapUiModel.SettingsSaveResult> peekSettingsSaveResult() {
        requireClientThread();
        return Optional.ofNullable(completedSettingsSave);
    }

    @Override
    public Optional<MapUiModel.SettingsSaveResult> consumeSettingsSaveResult(long operationId) {
        requireClientThread();
        MapUiModel.SettingsSaveResult result = completedSettingsSave;
        if (result == null || result.operation().operationId() != operationId) {
            return Optional.empty();
        }
        completedSettingsSave = null;
        return Optional.of(result);
    }

    private MapUiModel.ConfigActionStart startConfigAction(
            MapUiModel.ConfigActionKind kind,
            MapConfig previous,
            MapConfig applied,
            Optional<LayerSelectionTarget> layerSelection,
            int attempts
    ) {
        try {
            MapClientSession.ConfigUpdate update = session.updateConfigWithReceipt(ignored -> applied);
            MapUiModel.ConfigActionOperation operation = newConfigActionOperation(kind);
            pendingConfigAction = new PendingConfigAction(
                    operation,
                    previous,
                    update.config(),
                    layerSelection,
                    attempts,
                    0,
                    update.persisted()
            );
            return new MapUiModel.ConfigActionStart(Optional.of(operation), configActionSavingResult());
        } catch (RuntimeException failure) {
            return configActionRejected(error("screen.minecraft_map.error.settings_save"));
        }
    }

    private void processConfigActionCompletion() {
        PendingConfigAction pending = pendingConfigAction;
        if (pending == null) {
            return;
        }
        if (!session.isOpen()) {
            pendingConfigAction = null;
            rememberConfigActionResult(configActionCompleted(
                    pending,
                    MapUiModel.ConfigActionDurability.NOT_RECORDED,
                    error("screen.minecraft_map.error.settings_save")
            ));
            return;
        }
        if (!pending.persisted().isDone()) {
            return;
        }
        MapClientSession.ConfigPersistence persisted;
        try {
            persisted = pending.persisted().join();
        } catch (CompletionException failure) {
            persisted = MapClientSession.ConfigPersistence.NOT_RECORDED;
        }
        switch (persisted) {
            case COMMITTED -> completeDurableConfigAction(
                    pending,
                    MapUiModel.ConfigActionDurability.COMMITTED,
                    success(configActionSuccessKey(pending.operation().kind()))
            );
            case JOURNALED_PENDING -> completeDurableConfigAction(
                    pending,
                    MapUiModel.ConfigActionDurability.JOURNALED_PENDING,
                    error("screen.minecraft_map.error.settings_save_pending")
            );
            case NOT_RECORDED -> processUnrecordedConfigAction(pending);
        }
    }

    private void processUnrecordedConfigAction(PendingConfigAction pending) {
        if (pending.operation().kind() == MapUiModel.ConfigActionKind.FAIR_PLAY_ENABLE) {
            // Security invariant: a persistence failure must never re-enable radar for this
            // session. Keep Fair Play live and retry the same value a bounded number of times.
            if (pending.attempts() < MAX_FAIR_PLAY_PERSISTENCE_ATTEMPTS) {
                retryFairPlayPersistence(pending);
                return;
            }
            pendingConfigAction = null;
            rememberConfigActionResult(configActionCompleted(
                    pending,
                    MapUiModel.ConfigActionDurability.NOT_RECORDED,
                    error("screen.minecraft_map.error.fair_play_not_saved")
            ));
            return;
        }
        if (!session.restoreConfigAfterFailedPersistence(pending.applied(), pending.previous())) {
            return;
        }
        pendingConfigAction = null;
        rememberConfigActionResult(configActionCompleted(
                pending,
                MapUiModel.ConfigActionDurability.NOT_RECORDED,
                error("screen.minecraft_map.error.settings_save")
        ));
    }

    private void retryFairPlayPersistence(PendingConfigAction pending) {
        try {
            MapClientSession.ConfigUpdate update = session.updateConfigWithReceipt(
                    config -> config.withFairPlayMode(true)
            );
            pendingConfigAction = new PendingConfigAction(
                    pending.operation(),
                    pending.previous(),
                    update.config(),
                    Optional.empty(),
                    pending.attempts() + 1,
                    0,
                    update.persisted()
            );
        } catch (RuntimeException failure) {
            // The receipt may complete one client turn before the mutation gate becomes idle.
            // Bound the gate-handoff wait independently so three persistence attempts remain real.
            int startFailures = pending.retryStartFailures() + 1;
            if (startFailures >= MAX_FAIR_PLAY_RETRY_START_FAILURES) {
                pendingConfigAction = null;
                rememberConfigActionResult(configActionCompleted(
                        pending,
                        MapUiModel.ConfigActionDurability.NOT_RECORDED,
                        error("screen.minecraft_map.error.fair_play_not_saved")
                ));
            } else {
                pendingConfigAction = new PendingConfigAction(
                        pending.operation(),
                        pending.previous(),
                        pending.applied(),
                        Optional.empty(),
                        pending.attempts(),
                        startFailures,
                        pending.persisted()
                );
            }
        }
    }

    private void completeDurableConfigAction(
            PendingConfigAction pending,
            MapUiModel.ConfigActionDurability durability,
            MapUiModel.ActionResult result
    ) {
        pendingConfigAction = null;
        pending.layerSelection().ifPresent(target ->
                viewedLayers.put(target.dimensionId(), target.selection().layer()));
        rememberConfigActionResult(configActionCompleted(pending, durability, result));
    }

    private void rememberConfigActionResult(MapUiModel.ConfigActionResult completion) {
        while (completedConfigActions.size() >= MAX_COMPLETED_CONFIG_ACTIONS) {
            completedConfigActions.remove(completedConfigActions.keySet().iterator().next());
        }
        completedConfigActions.put(completion.operation().operationId(), completion);
    }

    private MapUiModel.ConfigActionOperation newConfigActionOperation(MapUiModel.ConfigActionKind kind) {
        long operationId = nextConfigActionOperationId;
        nextConfigActionOperationId = operationId == Long.MAX_VALUE ? 1L : operationId + 1L;
        return new MapUiModel.ConfigActionOperation(operationId, kind);
    }

    private static MapUiModel.ConfigActionStart configActionRejected(MapUiModel.ActionResult result) {
        return new MapUiModel.ConfigActionStart(Optional.empty(), result);
    }

    private static MapUiModel.ConfigActionResult configActionCompleted(
            PendingConfigAction pending,
            MapUiModel.ConfigActionDurability durability,
            MapUiModel.ActionResult result
    ) {
        return new MapUiModel.ConfigActionResult(pending.operation(), durability, result);
    }

    private static MapUiModel.ActionResult configActionSavingResult() {
        return MapUiModel.ActionResult.loading("screen.minecraft_map.status.settings_saving");
    }

    private static String configActionSuccessKey(MapUiModel.ConfigActionKind kind) {
        return switch (kind) {
            case LAYER_SELECTION -> "screen.minecraft_map.success.layer_selected";
            case FAIR_PLAY_ENABLE -> "screen.minecraft_map.success.fair_play_enabled";
        };
    }

    private boolean configMutationPending() {
        return pendingSettingsSave != null
                || pendingViewportSave != null
                || pendingMinimapShortcutSave != null
                || pendingRulesWarningSave != null
                || pendingConfigAction != null
                || pendingWaypointMutation != null
                || session.waypointMutationPending()
                || pendingProfileAction != null
                || session.profileActionPending();
    }

    @Override
    public void discardSettingsPreview() {
        if (pendingSettingsSave == null) {
            previewDraft = null;
        }
    }

    private void processSettingsSaveCompletion() {
        PendingSettingsSave pending = pendingSettingsSave;
        if (pending == null) {
            return;
        }
        if (!session.isOpen()) {
            pendingSettingsSave = null;
            completedSettingsSave = null;
            previewDraft = null;
            return;
        }
        if (!pending.persisted().isDone()) {
            return;
        }
        MapClientSession.ConfigPersistence persisted;
        try {
            persisted = pending.persisted().join();
        } catch (CompletionException failure) {
            persisted = MapClientSession.ConfigPersistence.NOT_RECORDED;
        }
        switch (persisted) {
            case COMMITTED -> {
                pendingSettingsSave = null;
                previewDraft = null;
                completedSettingsSave = settingsSaveCompleted(
                        pending,
                        MapUiModel.SettingsSaveDurability.COMMITTED,
                        success("screen.minecraft_map.success.settings_applied")
                );
            }
            case JOURNALED_PENDING -> {
                pendingSettingsSave = null;
                previewDraft = null;
                completedSettingsSave = settingsSaveCompleted(
                        pending,
                        MapUiModel.SettingsSaveDurability.JOURNALED_PENDING,
                        error("screen.minecraft_map.error.settings_save_pending")
                );
            }
            case NOT_RECORDED -> {
                if (!session.restoreConfigAfterFailedPersistence(pending.applied(), pending.previous())) {
                    // The writer completes its receipt immediately before publishing the idle state.
                    // Retry the rollback on the next client tick instead of racing that handoff.
                    return;
                }
                pendingSettingsSave = null;
                previewDraft = pending.operation().draft();
                completedSettingsSave = settingsSaveCompleted(
                        pending,
                        MapUiModel.SettingsSaveDurability.NOT_RECORDED,
                        error("screen.minecraft_map.error.settings_save")
                );
            }
        }
    }

    private MapUiModel.SettingsSaveOperation newSettingsSaveOperation(MapUiModel.SettingsDraft draft) {
        long operationId = nextSettingsOperationId;
        nextSettingsOperationId = operationId == Long.MAX_VALUE ? 1L : operationId + 1L;
        return new MapUiModel.SettingsSaveOperation(operationId, draft);
    }

    private static MapUiModel.SettingsSaveStart settingsSaveRejected(MapUiModel.ActionResult result) {
        return new MapUiModel.SettingsSaveStart(Optional.empty(), result);
    }

    private static MapUiModel.SettingsSaveResult settingsSaveCompleted(
            PendingSettingsSave pending,
            MapUiModel.SettingsSaveDurability durability,
            MapUiModel.ActionResult result
    ) {
        return new MapUiModel.SettingsSaveResult(pending.operation(), durability, result);
    }

    private static MapUiModel.ActionResult savingSettingsResult() {
        return new MapUiModel.ActionResult(
                MapUiModel.Status.LOADING,
                Optional.of(MapUiModel.Message.of("screen.minecraft_map.status.settings_saving"))
        );
    }

    @Override
    public MapUiModel.SettingsDraft resetCategory(
            MapUiModel.SettingsDraft current,
            MapUiModel.SettingsCategory category
    ) {
        requireClientThread();
        if (configMutationPending() || writeUnavailable().isPresent()) {
            return current;
        }
        MapConfig defaults = MapConfig.defaults();
        Map<String, MapUiModel.SettingValue> values = new LinkedHashMap<>(current.values());
        for (MapUiModel.SettingEntry entry : settingEntries(defaults, session.snapshot())) {
            if (entry.category() == category) {
                values.put(entry.id(), entry.committedValue());
            }
        }
        return new MapUiModel.SettingsDraft(values);
    }

    @Override
    public MapUiModel.SettingsDraft resetAllSettings(MapUiModel.SettingsDraft current) {
        requireClientThread();
        if (configMutationPending() || writeUnavailable().isPresent()) {
            return current;
        }
        return MapUiModel.SettingsDraft.fromEntries(settingEntries(MapConfig.defaults(), session.snapshot()));
    }

    @Override
    public MapUiModel.ActionResult activateSetting(String settingId) {
        requireClientThread();
        if (SETTING_LANGUAGE.equals(settingId)) {
            client.setScreen(new LanguageOptionsScreen(
                    client.currentScreen,
                    client.options,
                    client.getLanguageManager()
            ));
            return success("screen.minecraft_map.success.native_screen_opened");
        }
        if (SETTING_PROFILES.equals(settingId)) {
            if (pendingSettingsSave != null || !session.isOpen() || !session.snapshot().active()) {
                return disabled("screen.minecraft_map.action.disabled.disconnected");
            }
            client.setScreen(new ProfileManagerScreen(client.currentScreen, this));
            return success("screen.minecraft_map.success.native_screen_opened");
        }
        if (SETTING_RECOVERY.equals(settingId)) {
            return requestDataRecovery();
        }
        return disabled("screen.minecraft_map.action.bridge_unavailable");
    }

    @Override
    public MapUiModel.ActionResult requestDataRecovery() {
        requireClientThread();
        if (recoveryRequired()) {
            recoveryConfirmation.run();
            return success("screen.minecraft_map.success.recovery_opened");
        }
        if (session.isOpen() && session.snapshot().recoveryPending() && sessionEvents.retryOpen()) {
            return MapUiModel.ActionResult.loading("screen.minecraft_map.status.open_retrying");
        }
        return disabled("message.minecraft_map.recovery.none");
    }

    @Override
    public ProfileUiModel.ActionResult requestProfileDataRecovery() {
        requireClientThread();
        if (recoveryRequired()) {
            recoveryConfirmation.run();
            return ProfileUiModel.ActionResult.success("screen.minecraft_map.profile.success.recovery_opened");
        }
        if (session.isOpen() && session.snapshot().recoveryPending() && sessionEvents.retryOpen()) {
            return ProfileUiModel.ActionResult.loading("screen.minecraft_map.status.open_retrying");
        }
        return ProfileUiModel.ActionResult.disabled("message.minecraft_map.recovery.none");
    }

    @Override
    public ProfileUiModel.ActionResult retryProfileLoad() {
        requireClientThread();
        return sessionEvents.retryOpen()
                ? ProfileUiModel.ActionResult.loading("screen.minecraft_map.status.open_retrying")
                : ProfileUiModel.ActionResult.disabled("screen.minecraft_map.profile.action.disabled.state");
    }

    @Override
    public boolean recoveryRequired() {
        return sessionEvents.presentationState().status()
                == ClientSessionEventBridge.PresentationStatus.RECOVERY_REQUIRED;
    }

    private ProfileUiModel.ActionResult presentProfileRecovery(
            RecoveringJsonFile.RecoveryRequiredException failure
    ) {
        sessionEvents.presentRecovery(failure.recoveryRequest());
        resetTransientState();
        return ProfileUiModel.ActionResult.disabled("screen.minecraft_map.profile.disabled.recovery");
    }

    @Override
    public Optional<MapTileSnapshot> active(MapTileKey key) {
        requireClientThread();
        if (!session.isOpen()) {
            return Optional.empty();
        }
        try {
            return session.activeTile(key);
        } catch (RuntimeException failure) {
            return Optional.empty();
        }
    }

    @Override
    public void request(MapTileKey key) {
        requireClientThread();
        if (!session.isOpen()) {
            return;
        }
        try {
            session.requestTile(key).exceptionally(failure -> Optional.empty());
        } catch (RuntimeException ignored) {
            // The next screen refresh may retry; repository queues remain bounded.
        }
    }

    @Override
    public boolean hudEnabled() {
        requireClientThread();
        return session.isOpen() && session.config().minimap().enabled();
    }

    @Override
    public Optional<HudMapState> hudState() {
        requireClientThread();
        if (!session.isOpen()) {
            return Optional.empty();
        }
        SessionSnapshot snapshot = session.snapshot();
        if (!snapshot.active() || snapshot.player().isEmpty() || snapshot.profileId().isEmpty()
                || snapshot.dimensionId().isEmpty() || snapshot.layer().isEmpty()) {
            return Optional.empty();
        }
        MapConfig config = effectiveConfig(snapshot.config());
        MapConfig.MinimapSettings minimap = config.minimap();
        SessionSnapshot.PlayerPosition player = snapshot.player().orElseThrow();
        List<HudMarker> markers = cachedHudMarkers;
        return Optional.of(new HudMapState(
                true,
                minimap.enabled(),
                snapshot.profileId().orElseThrow(),
                snapshot.dimensionId().orElseThrow(),
                snapshot.layer().orElseThrow(),
                player.x(), player.y(), player.z(), player.yaw(),
                Math.max(48, Math.min(512, (int) Math.round(minimap.size() * minimap.guiScale()))),
                minimap.margin(),
                1.0D / minimap.zoom(),
                opacity(minimap.opacity()),
                minimap.shape() == MapConfig.MinimapShape.CIRCLE
                        ? HudMapState.Shape.CIRCLE : HudMapState.Shape.SQUARE,
                switch (minimap.corner()) {
                    case TOP_LEFT -> HudMapState.Position.TOP_LEFT;
                    case TOP_RIGHT -> HudMapState.Position.TOP_RIGHT;
                    case TOP_CENTER -> HudMapState.Position.TOP_CENTER;
                    case BOTTOM_CENTER -> HudMapState.Position.BOTTOM_CENTER;
                    case BOTTOM_LEFT -> HudMapState.Position.BOTTOM_LEFT;
                    case BOTTOM_RIGHT -> HudMapState.Position.BOTTOM_RIGHT;
                },
                minimap.orientation() == MapConfig.MinimapOrientation.PLAYER_ROTATED,
                minimap.border(),
                minimap.showCoordinates(),
                minimap.showCardinals(),
                minimap.showBiome(),
                minimap.showHeight(),
                minimap.showChunkBoundaries(),
                minimap.showWaypointDistance(),
                currentBiomeId(),
                config.privacyMode(),
                revision(snapshot),
                config.entityRadarEnabled() && !config.fairPlayMode() ? snapshot.radar() : List.of(),
                markers
        ));
    }

    @Override
    public boolean worldWaypointsEnabled() {
        requireClientThread();
        return session.isOpen() && session.config().waypoints().beaconEnabled();
    }

    @Override
    public List<WorldWaypointMarker> visibleWorldMarkers() {
        requireClientThread();
        return session.isOpen() ? cachedWorldMarkers : List.of();
    }

    @Override
    public ProfileUiModel.ProfileView profileView() {
        requireClientThread();
        if (!session.isOpen()) {
            ClientSessionEventBridge.PresentationState state = sessionEvents.presentationState();
            if (state.status() == ClientSessionEventBridge.PresentationStatus.RECOVERY_REQUIRED) {
                return new ProfileUiModel.ProfileView(
                        0L,
                        ProfileUiModel.Status.STALE,
                        Optional.of(ProfileUiModel.Message.of(
                                "screen.minecraft_map.profile.warning.rebuild_required"
                        )),
                        List.of(),
                        ProfileUiModel.ActionAvailability.disabled(
                                "screen.minecraft_map.profile.disabled.recovery"
                        ),
                        Optional.empty()
                );
            }
            if (state.status() == ClientSessionEventBridge.PresentationStatus.FAILED) {
                return ProfileUiModel.ProfileView.error("screen.minecraft_map.profile.error.open_failed");
            }
            if (state.status() == ClientSessionEventBridge.PresentationStatus.DISCONNECTED) {
                return new ProfileUiModel.ProfileView(
                        0L,
                        ProfileUiModel.Status.DISABLED,
                        Optional.of(ProfileUiModel.Message.of("screen.minecraft_map.status.disconnected")),
                        List.of(),
                        ProfileUiModel.ActionAvailability.disabled(
                                "screen.minecraft_map.action.disabled.disconnected"
                        ),
                        Optional.empty()
                );
            }
            return ProfileUiModel.ProfileView.loading();
        }
        SessionSnapshot snapshot = session.snapshot();
        boolean actionPending = configMutationPending();
        String selected = snapshot.selectedManualProfileId().orElse("");
        long activeCount = snapshot.profiles().stream().filter(profile -> !profile.archived()).count();
        List<ProfileUiModel.ProfileEntryView> entries = snapshot.profiles().stream()
                .sorted(Comparator.comparing(ProfileCatalogEntry::archived)
                        .thenComparingLong(ProfileCatalogEntry::createdAtEpochMillis))
                .map(profile -> profileEntry(
                        profile,
                        selected,
                        activeCount,
                        snapshot.recoveryPending(),
                        actionPending
                ))
                .toList();
        ProfileUiModel.ActionAvailability create = actionPending
                ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.action.disabled.busy")
                : snapshot.recoveryPending()
                ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.recovery")
                : entries.size() >= ProfileUiModel.MAX_PROFILES
                        ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.limit")
                        : ProfileUiModel.ActionAvailability.available();
        return new ProfileUiModel.ProfileView(
                revision(snapshot),
                actionPending
                        ? ProfileUiModel.Status.LOADING
                        : snapshot.recoveryPending() ? ProfileUiModel.Status.STALE : ProfileUiModel.Status.READY,
                actionPending
                        ? Optional.of(ProfileUiModel.Message.of("screen.minecraft_map.profile.state.loading"))
                        : snapshot.recoveryPending()
                        ? Optional.of(ProfileUiModel.Message.of("screen.minecraft_map.profile.warning.recovery"))
                        : Optional.empty(),
                entries,
                create,
                Optional.ofNullable(pendingProfileAction).map(PendingProfileAction::operation)
        );
    }

    @Override
    public ProfileUiModel.ActionStart createProfile(String displayName) {
        requireClientThread();
        return startProfileAction(
                () -> session.createProfile(displayName.strip()),
                "screen.minecraft_map.profile.error.save"
        );
    }

    @Override
    public ProfileUiModel.ActionStart renameProfile(String opaqueToken, String displayName) {
        requireClientThread();
        if (displayName.isBlank()) {
            return rejectedProfileAction(ProfileUiModel.ActionResult.error(
                    "screen.minecraft_map.profile.error.name_required"
            ));
        }
        return startProfileAction(
                () -> session.renameProfile(opaqueToken, displayName.strip()),
                "screen.minecraft_map.profile.error.save"
        );
    }

    @Override
    public ProfileUiModel.ActionStart switchProfile(String opaqueToken) {
        requireClientThread();
        return startProfileAction(
                () -> session.switchProfile(opaqueToken),
                "screen.minecraft_map.profile.error.switch"
        );
    }

    @Override
    public ProfileUiModel.ActionStart archiveProfile(String opaqueToken) {
        requireClientThread();
        return startProfileAction(
                () -> session.archiveProfile(opaqueToken),
                "screen.minecraft_map.profile.error.archive"
        );
    }

    @Override
    public ProfileUiModel.ActionStart unarchiveProfile(String opaqueToken) {
        requireClientThread();
        return startProfileAction(
                () -> session.unarchiveProfile(opaqueToken),
                "screen.minecraft_map.profile.error.save"
        );
    }

    @Override
    public Optional<ProfileUiModel.ActionCompletion> consumeProfileActionResult(long operationId) {
        requireClientThread();
        return Optional.ofNullable(completedProfileActions.remove(operationId));
    }

    @Override
    public Optional<ProfileUiModel.ActionCompletion> claimLatestProfileActionResult() {
        requireClientThread();
        if (completedProfileActions.isEmpty()) {
            return Optional.empty();
        }
        Long latestOperationId = null;
        for (Long operationId : completedProfileActions.keySet()) {
            latestOperationId = operationId;
        }
        ProfileUiModel.ActionCompletion latest = completedProfileActions.get(latestOperationId);
        completedProfileActions.clear();
        return Optional.ofNullable(latest);
    }

    private ProfileUiModel.ActionStart startProfileAction(
            ProfileActionSupplier supplier,
            String failureKey
    ) {
        if (configMutationPending()) {
            return rejectedProfileAction(profileActionBusyResult());
        }
        try {
            String previousProfileId = session.snapshot().profileId().orElse("unavailable");
            MapClientSession.ProfileActionReceipt<ProfileCatalogEntry> receipt = supplier.start();
            if (!receipt.accepted()) {
                return rejectedProfileAction(profileActionBusyResult());
            }
            ProfileUiModel.ActionOperation operation = new ProfileUiModel.ActionOperation(
                    receipt.operationId(),
                    profileActionKind(receipt.kind())
            );
            pendingProfileAction = new PendingProfileAction(
                    operation,
                    previousProfileId,
                    failureKey,
                    receipt.outcome()
            );
            return new ProfileUiModel.ActionStart(
                    Optional.of(operation),
                    ProfileUiModel.ActionResult.loading("screen.minecraft_map.profile.state.loading")
            );
        } catch (RecoveringJsonFile.RecoveryRequiredException failure) {
            return rejectedProfileAction(presentProfileRecovery(failure));
        } catch (IOException | RuntimeException failure) {
            return rejectedProfileAction(ProfileUiModel.ActionResult.error(failureKey));
        }
    }

    private void processProfileActionCompletion() {
        PendingProfileAction pending = pendingProfileAction;
        if (pending == null || !pending.outcome().isDone()) {
            return;
        }
        MapClientSession.ProfileActionOutcome<ProfileCatalogEntry> outcome;
        try {
            outcome = pending.outcome().join();
        } catch (CompletionException failure) {
            outcome = new MapClientSession.ProfileActionOutcome<>(
                    MapClientSession.ProfileActionStatus.FAILED,
                    Optional.empty(),
                    Optional.of(unwrapCompletionFailure(failure))
            );
        }
        pendingProfileAction = null;

        ProfileUiModel.ActionCompletion completion = switch (outcome.status()) {
            case COMMITTED -> {
                String currentProfileId = session.isOpen()
                        ? session.snapshot().profileId().orElse("unavailable")
                        : "unavailable";
                if (!pending.previousProfileId().equals(currentProfileId)) {
                    resetMapTransientState();
                }
                yield profileActionCompletion(
                        pending,
                        ProfileUiModel.ActionCompletionStatus.COMMITTED,
                        ProfileUiModel.ActionResult.success(profileActionSuccessKey(pending.operation().kind()))
                );
            }
            case REJECTED -> profileActionCompletion(
                    pending,
                    ProfileUiModel.ActionCompletionStatus.REJECTED,
                    profileActionBusyResult()
            );
            case FAILED -> {
                Throwable failure = unwrapCompletionFailure(outcome.failure().orElseThrow());
                ProfileUiModel.ActionResult result = failure instanceof RecoveringJsonFile.RecoveryRequiredException recovery
                        ? presentProfileRecovery(recovery)
                        : ProfileUiModel.ActionResult.error(pending.failureKey());
                yield profileActionCompletion(
                        pending,
                        ProfileUiModel.ActionCompletionStatus.FAILED,
                        result
                );
            }
            case STALE -> profileActionCompletion(
                    pending,
                    ProfileUiModel.ActionCompletionStatus.STALE,
                    new ProfileUiModel.ActionResult(ProfileUiModel.Status.STALE, Optional.empty())
            );
        };
        rememberProfileActionCompletion(completion);
    }

    private void rememberProfileActionCompletion(ProfileUiModel.ActionCompletion completion) {
        while (completedProfileActions.size() >= MAX_COMPLETED_PROFILE_ACTIONS) {
            completedProfileActions.remove(completedProfileActions.keySet().iterator().next());
        }
        completedProfileActions.put(completion.operation().operationId(), completion);
    }

    private static ProfileUiModel.ActionCompletion profileActionCompletion(
            PendingProfileAction pending,
            ProfileUiModel.ActionCompletionStatus status,
            ProfileUiModel.ActionResult result
    ) {
        return new ProfileUiModel.ActionCompletion(pending.operation(), status, result);
    }

    private static ProfileUiModel.ActionStart rejectedProfileAction(ProfileUiModel.ActionResult result) {
        return new ProfileUiModel.ActionStart(Optional.empty(), result);
    }

    private static ProfileUiModel.ActionResult profileActionBusyResult() {
        return ProfileUiModel.ActionResult.disabled("screen.minecraft_map.profile.action.disabled.busy");
    }

    private static ProfileUiModel.ActionKind profileActionKind(MapClientSession.ProfileActionKind kind) {
        return switch (kind) {
            case CREATE -> ProfileUiModel.ActionKind.CREATE;
            case SWITCH -> ProfileUiModel.ActionKind.SWITCH;
            case RENAME -> ProfileUiModel.ActionKind.RENAME;
            case ARCHIVE -> ProfileUiModel.ActionKind.ARCHIVE;
            case UNARCHIVE -> ProfileUiModel.ActionKind.UNARCHIVE;
        };
    }

    private static String profileActionSuccessKey(ProfileUiModel.ActionKind kind) {
        return switch (kind) {
            case CREATE -> "screen.minecraft_map.profile.success.created";
            case SWITCH -> "screen.minecraft_map.profile.success.switched";
            case RENAME -> "screen.minecraft_map.profile.success.renamed";
            case ARCHIVE -> "screen.minecraft_map.profile.success.archived";
            case UNARCHIVE -> "screen.minecraft_map.profile.success.unarchived";
        };
    }

    private static Throwable unwrapCompletionFailure(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    public MapUiModel.ActionResult enableFairPlay() {
        return enableFairPlayWithReceipt().result();
    }

    public MapUiModel.ConfigActionStart enableFairPlayWithReceipt() {
        requireClientThread();
        if (!session.isOpen()) {
            return configActionRejected(disabled("screen.minecraft_map.action.disabled.disconnected"));
        }
        if (pendingConfigAction != null
                && pendingConfigAction.operation().kind() == MapUiModel.ConfigActionKind.FAIR_PLAY_ENABLE) {
            return new MapUiModel.ConfigActionStart(
                    Optional.of(pendingConfigAction.operation()),
                    configActionSavingResult()
            );
        }
        if (configMutationPending()) {
            return configActionRejected(configActionSavingResult());
        }
        SessionSnapshot snapshot = session.snapshot();
        if (!snapshot.active()) {
            return configActionRejected(disabled("screen.minecraft_map.action.disabled.disconnected"));
        }
        if (snapshot.config().fairPlayMode()) {
            // The loaded value already has durable provenance; no new receipt is necessary.
            return configActionRejected(success("screen.minecraft_map.success.fair_play_enabled"));
        }
        MapConfig previous = snapshot.config();
        return startConfigAction(
                MapUiModel.ConfigActionKind.FAIR_PLAY_ENABLE,
                previous,
                previous.withFairPlayMode(true),
                Optional.empty(),
                1
        );
    }

    public void markRulesWarningShown() {
        requireClientThread();
        if (!session.isOpen() || rulesWarningSuppressedForSession) {
            return;
        }
        rulesWarningSuppressedForSession = true;
        if (session.config().serverRulesWarningShown()) {
            return;
        }
        rulesWarningSaveQueued = true;
    }

    private void tryStartQueuedRulesWarningSave() {
        if (!rulesWarningSaveQueued || pendingRulesWarningSave != null || !session.isOpen()
                || configMutationPending() || writeUnavailable().isPresent()) {
            return;
        }
        MapConfig previous = session.config();
        if (previous.serverRulesWarningShown()) {
            rulesWarningSaveQueued = false;
            return;
        }
        try {
            MapClientSession.ConfigUpdate update = session.updateConfigWithReceipt(config -> new MapConfig(
                    config.minimap(), config.worldMap(), config.radar(), config.waypoints(),
                    config.renderingMode(), config.performance(), config.fairPlayMode(),
                    config.privacyMode(), config.reducedMotion(), true, config.controls()
            ));
            rulesWarningSaveQueued = false;
            pendingRulesWarningSave = new PendingRulesWarningSave(
                    previous,
                    update.config(),
                    update.persisted()
            );
        } catch (RuntimeException ignored) {
            // A currently active config receipt may release its gate next tick. The warning is
            // suppressed explicitly for this session while the coalesced write waits to start.
        }
    }

    private void processRulesWarningSaveCompletion() {
        PendingRulesWarningSave pending = pendingRulesWarningSave;
        if (pending == null) {
            return;
        }
        if (!session.isOpen()) {
            pendingRulesWarningSave = null;
            rulesWarningSaveQueued = false;
            return;
        }
        if (!pending.persisted().isDone()) {
            return;
        }
        MapClientSession.ConfigPersistence persisted;
        try {
            persisted = pending.persisted().join();
        } catch (CompletionException failure) {
            persisted = MapClientSession.ConfigPersistence.NOT_RECORDED;
        }
        if (persisted == MapClientSession.ConfigPersistence.NOT_RECORDED) {
            if (!session.restoreConfigAfterFailedPersistence(pending.applied(), pending.previous())) {
                return;
            }
        }
        pendingRulesWarningSave = null;
        // COMMITTED and JOURNALED_PENDING have durable intent. NOT_RECORDED restores the
        // previous config, while rulesWarningSuppressedForSession prevents duplicate prompts.
    }

    private MapUiModel.WorldMapView worldMapView(SessionSnapshot snapshot, MapConfig config) {
        String profileId = snapshot.profileId().orElse("unavailable");
        String activeDimension = snapshot.dimensionId().orElse(MapLayerPolicy.OVERWORLD);
        observeContext(snapshot, config);
        String dimension = viewedDimension == null ? activeDimension : viewedDimension;
        boolean playerInViewedDimension = dimension.equals(activeDimension);
        SessionSnapshot.PlayerPosition actualPlayer = snapshot.player()
                .orElse(new SessionSnapshot.PlayerPosition(0.0D, 0.0D, 0.0D, 0.0F));
        MapLayer layer = selectedLayer(snapshot, dimension, playerInViewedDimension);
        MapUiModel.Viewport viewport = viewports.computeIfAbsent(
                viewportKey(dimension, layer),
                ignored -> initialViewport(
                        config,
                        dimension,
                        playerInViewedDimension
                                ? actualPlayer
                                : new SessionSnapshot.PlayerPosition(0.0D, layerCenterY(layer), 0.0D, 0.0F)
                )
        );
        SessionSnapshot.PlayerPosition player = playerInViewedDimension
                ? actualPlayer
                : new SessionSnapshot.PlayerPosition(
                        viewport.centerX(), layerCenterY(layer), viewport.centerZ(), 0.0F
                );
        return new MapUiModel.WorldMapView(
                revision(snapshot),
                presentationStatus(snapshot),
                statusMessage(snapshot),
                profileId,
                dimension,
                layer,
                viewport,
                player.x(), player.y(), player.z(), player.yaw(),
                dimensionOptions(activeDimension, dimension),
                layerOptions(layer),
                waypointViews(snapshot, config),
                playerInViewedDimension && config.entityRadarEnabled() && !config.fairPlayMode()
                        ? snapshot.radar() : List.of(),
                colorOptions(), iconOptions(), groupOptions(snapshot.customWaypointGroups()),
                config.fairPlayMode(),
                config.privacyMode(),
                playerInViewedDimension,
                session.isOpen() && waypointUndoAvailable,
                activeDimension,
                actualPlayer.x(), actualPlayer.y(), actualPlayer.z()
        );
    }

    /**
     * Builds the settings canvas from immutable/current values only. Unlike the full map adapter,
     * this method must not observe context, allocate the complete waypoint catalog, or enqueue a
     * viewport write: a live preview is never allowed to mutate committed or transient map state.
     */
    private MapUiModel.WorldMapView settingsPreviewMapView(SessionSnapshot snapshot, MapConfig config) {
        String profileId = snapshot.profileId().orElse("unavailable");
        String activeDimension = snapshot.dimensionId().orElse(MapLayerPolicy.OVERWORLD);
        String dimension = viewedDimension == null ? activeDimension : viewedDimension;
        boolean playerInViewedDimension = dimension.equals(activeDimension);
        SessionSnapshot.PlayerPosition actualPlayer = snapshot.player()
                .orElse(new SessionSnapshot.PlayerPosition(0.0D, 0.0D, 0.0D, 0.0F));
        MapLayer layer = selectedLayer(snapshot, dimension, playerInViewedDimension);
        MapUiModel.Viewport viewport = viewports.get(viewportKey(dimension, layer));
        if (viewport == null) {
            viewport = initialViewport(
                    config,
                    dimension,
                    playerInViewedDimension
                            ? actualPlayer
                            : new SessionSnapshot.PlayerPosition(0.0D, layerCenterY(layer), 0.0D, 0.0F)
            );
        }
        SessionSnapshot.PlayerPosition player = playerInViewedDimension
                ? actualPlayer
                : new SessionSnapshot.PlayerPosition(
                        viewport.centerX(), layerCenterY(layer), viewport.centerZ(), 0.0F
                );
        return new MapUiModel.WorldMapView(
                revision(snapshot),
                presentationStatus(snapshot),
                statusMessage(snapshot),
                profileId,
                dimension,
                layer,
                viewport,
                player.x(), player.y(), player.z(), player.yaw(),
                List.of(),
                List.of(),
                List.of(),
                playerInViewedDimension && config.entityRadarEnabled() && !config.fairPlayMode()
                        ? snapshot.radar() : List.of(),
                List.of(), List.of(), List.of(),
                config.fairPlayMode(),
                config.privacyMode(),
                playerInViewedDimension,
                false,
                activeDimension,
                actualPlayer.x(), actualPlayer.y(), actualPlayer.z()
        );
    }

    /**
     * Tracks the active profile/dimension and schedules bounded, coalesced view persistence. The
     * latest authoritative automatic layer is cached for off-dimension browsing, while viewport
     * writes remain bounded and coalesced.
     */
    private void observeContext(SessionSnapshot snapshot, MapConfig config) {
        String profileId = snapshot.profileId().orElse("unavailable");
        String activeDimension = snapshot.dimensionId().orElse(MapLayerPolicy.OVERWORLD);
        if (!profileId.equals(observedProfileId)) {
            observedProfileId = profileId;
            viewedDimension = null;
            viewedLayers.clear();
            viewports.clear();
            knownDimensions.clear();
            pendingViewports.clear();
            viewportSaveTicks = 0;
            observedActiveDimension = null;
        }
        if (!activeDimension.equals(observedActiveDimension)) {
            observedActiveDimension = activeDimension;
            viewedDimension = null;
        }
        rememberDimension(activeDimension);
        config.worldMap().dimensionViews().keySet().forEach(this::rememberDimension);
        if (snapshot.waypointRevision() != observedWaypointRevision) {
            observedWaypointRevision = snapshot.waypointRevision();
            snapshot.waypoints().stream().map(Waypoint::dimensionId).forEach(this::rememberDimension);
            snapshot.latestDeath().map(DeathPoint::dimensionId).ifPresent(this::rememberDimension);
        }
        if (!snapshot.active()) {
            return;
        }
        snapshot.player().ifPresent(player -> {
            MapLayer layer = snapshot.layer().orElse(MapLayer.surface());
            viewedLayers.put(activeDimension, layer);
            MapConfig.DimensionView saved = config.worldMap().dimensionViews().get(activeDimension);
            if (saved == null && config.worldMap().dimensionViews().size() >= MAX_KNOWN_DIMENSIONS) {
                return;
            }
            boolean followBandChanged = saved != null
                    && MapLayerPolicy.persistedMode(activeDimension, config)
                    == MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                    && layer.kind() == MapLayer.Kind.CAVE
                    && saved.lockedSliceLayer() != layer.index();
            if (saved != null && !followBandChanged) {
                return;
            }
            MapUiModel.Viewport viewport = saved == null
                    ? new MapUiModel.Viewport(
                            player.x(),
                            player.z(),
                            blocksPerPixel(config.worldMap().defaultZoom())
                    )
                    : new MapUiModel.Viewport(
                            saved.centerX(),
                            saved.centerZ(),
                            blocksPerPixel(saved.zoom())
                    );
            PendingViewport pending = new PendingViewport(activeDimension, layer, viewport);
            if (followBandChanged) {
                pendingViewports.put(activeDimension, pending);
            } else {
                pendingViewports.putIfAbsent(activeDimension, pending);
            }
        });
    }

    private MapLayer selectedLayer(
            SessionSnapshot snapshot,
            String dimension,
            boolean activeDimension
    ) {
        return presentedLayer(
                snapshot.layer(),
                activeDimension,
                Optional.ofNullable(viewedLayers.get(dimension))
        );
    }

    static MapLayer presentedLayer(
            Optional<MapLayer> activeLayer,
            boolean activeDimension,
            Optional<MapLayer> lastViewedLayer
    ) {
        Objects.requireNonNull(activeLayer, "activeLayer");
        Objects.requireNonNull(lastViewedLayer, "lastViewedLayer");
        return activeDimension
                ? activeLayer.orElse(MapLayer.surface())
                : lastViewedLayer.orElse(MapLayer.surface());
    }

    private List<MapUiModel.WaypointView> waypointViews(
            SessionSnapshot snapshot,
            MapConfig config
    ) {
        TeleportViewState teleportState = teleportViewState();
        WaypointViewCacheKey cacheKey = new WaypointViewCacheKey(
                snapshot.generation(),
                snapshot.profileId().orElse("unavailable"),
                snapshot.waypointRevision(),
                config.fairPlayMode(),
                teleportState,
                client.getLanguageManager().getLanguage(),
                snapshot.latestDeath()
        );
        if (cacheKey.equals(waypointViewCacheKey)) {
            return cachedWaypointViews;
        }
        List<MapUiModel.WaypointView> result = new ArrayList<>(snapshot.waypoints().size() + 1);
        for (Waypoint waypoint : snapshot.waypoints()) {
            WaypointTeleportController.Availability availability = teleport.availability(client, waypoint, config.fairPlayMode());
            result.add(new MapUiModel.WaypointView(
                    waypoint.id(), waypoint.name(), argb(waypoint.colorRgb()),
                    waypoint.iconId(), waypoint.group(), waypoint.dimensionId(),
                    waypoint.x(), waypoint.y(), waypoint.z(), waypoint.createdAtEpochMillis(),
                    waypoint.visible(), false, waypoint.favorite(),
                    availability == WaypointTeleportController.Availability.AVAILABLE,
                    availability == WaypointTeleportController.Availability.AVAILABLE
                            ? Optional.empty() : Optional.of(availability.translationKey())
            ));
        }
        snapshot.latestDeath().ifPresent(death -> {
            Waypoint virtual = deathAsWaypoint(death);
            WaypointTeleportController.Availability availability = teleport.availability(client, virtual, config.fairPlayMode());
            result.add(new MapUiModel.WaypointView(
                    deathId(snapshot, death),
                    I18n.translate("screen.minecraft_map.waypoint.death.name"),
                    0xFFEB5757,
                    "minecraft_map:death", "danger", death.dimensionId(),
                    death.x(), death.y(), death.z(), death.diedAtEpochMillis(),
                    true, true, false,
                    availability == WaypointTeleportController.Availability.AVAILABLE,
                    availability == WaypointTeleportController.Availability.AVAILABLE
                            ? Optional.empty() : Optional.of(availability.translationKey())
            ));
        });
        cachedWaypointViews = MapUiModel.immutableWaypointViews(result);
        waypointViewCacheKey = cacheKey;
        return cachedWaypointViews;
    }

    private TeleportViewState teleportViewState() {
        var network = client.getNetworkHandler();
        if (client.player == null || client.world == null || network == null) {
            return new TeleportViewState("disconnected", false);
        }
        return new TeleportViewState(
                client.world.getRegistryKey().getValue().toString(),
                network.getCommandDispatcher().getRoot().getChild("tp") != null
        );
    }

    private void refreshSpatialMarkerCache(SessionSnapshot snapshot) {
        if (!snapshot.active() || snapshot.player().isEmpty() || snapshot.dimensionId().isEmpty()) {
            clearSpatialMarkerCache();
            return;
        }
        SessionSnapshot.PlayerPosition player = snapshot.player().orElseThrow();
        String dimension = snapshot.dimensionId().orElseThrow();
        int chunkX = Math.floorDiv((int) Math.floor(player.x()), 16);
        int sectionY = Math.floorDiv((int) Math.floor(player.y()), 16);
        int chunkZ = Math.floorDiv((int) Math.floor(player.z()), 16);
        boolean rebuildHud = snapshot.waypointRevision() != spatialWaypointRevision
                || !dimension.equals(spatialDimension)
                || chunkX != spatialPlayerChunkX
                || chunkZ != spatialPlayerChunkZ;
        if (rebuildHud) {
            spatialMarkers = nearestSpatialMarkers(snapshot, dimension, player, MAX_HUD_MARKERS, false);
            spatialWaypointRevision = snapshot.waypointRevision();
            spatialDimension = dimension;
            spatialPlayerChunkX = chunkX;
            spatialPlayerChunkZ = chunkZ;
        }

        MapConfig config = snapshot.config();
        boolean beaconsEnabled = config.waypoints().beaconEnabled();
        boolean rebuildWorld = snapshot.waypointRevision() != worldSpatialWaypointRevision
                || !dimension.equals(worldSpatialDimension)
                || chunkX != worldPlayerChunkX
                || sectionY != worldPlayerSectionY
                || chunkZ != worldPlayerChunkZ;
        if (beaconsEnabled && rebuildWorld) {
            worldSpatialMarkers = nearestSpatialMarkers(
                    snapshot,
                    dimension,
                    player,
                    MAX_WORLD_MARKER_CANDIDATES,
                    true
            );
            worldSpatialWaypointRevision = snapshot.waypointRevision();
            worldSpatialDimension = dimension;
            worldPlayerChunkX = chunkX;
            worldPlayerSectionY = sectionY;
            worldPlayerChunkZ = chunkZ;
        }

        double hudRadius = config.minimap().size() * (1.0D / config.minimap().zoom()) * 0.5D;
        double hudRadiusSquared = hudRadius * hudRadius;
        boolean showEdge = config.waypoints().edgeIndicatorEnabled();
        ArrayList<HudMarker> hud = new ArrayList<>(Math.min(spatialMarkers.size(), MAX_HUD_MARKERS));
        for (SpatialMarker marker : spatialMarkers) {
            if (showEdge || distanceSquared(marker.x(), marker.z(), player.x(), player.z()) <= hudRadiusSquared) {
                hud.add(new HudMarker(
                        marker.x(), marker.z(), marker.argb(), marker.iconId(), marker.deathPoint()
                ));
            }
        }
        cachedHudMarkers = List.copyOf(hud);

        if (!beaconsEnabled) {
            cachedWorldMarkers = List.of();
            return;
        }
        double paddedDistance = WORLD_MARKER_DISTANCE + SPATIAL_CACHE_PADDING;
        double paddedDistanceSquared = paddedDistance * paddedDistance;
        ArrayList<WorldWaypointMarker> world = new ArrayList<>(MAX_WORLD_MARKER_CANDIDATES);
        worldSpatialMarkers.stream()
                .filter(SpatialMarker::deathPoint)
                .findFirst()
                .filter(marker -> distanceSquared(
                        marker.x(), marker.y(), marker.z(),
                        player.x(), player.y(), player.z()
                ) <= paddedDistanceSquared)
                .ifPresent(marker -> world.add(worldWaypointMarker(marker)));
        for (SpatialMarker marker : worldSpatialMarkers) {
            if (marker.deathPoint()) {
                continue;
            }
            if (distanceSquared(
                    marker.x(), marker.y(), marker.z(),
                    player.x(), player.y(), player.z()
            ) <= paddedDistanceSquared) {
                world.add(worldWaypointMarker(marker));
            }
        }
        cachedWorldMarkers = List.copyOf(world);
    }

    private static WorldWaypointMarker worldWaypointMarker(SpatialMarker marker) {
        return new WorldWaypointMarker(
                marker.x(), marker.y(), marker.z(), marker.argb(), marker.deathPoint()
        );
    }

    private static List<SpatialMarker> nearestSpatialMarkers(
            SessionSnapshot snapshot,
            String dimension,
            SessionSnapshot.PlayerPosition player,
            int limit,
            boolean threeDimensional
    ) {
        Optional<DeathPoint> death = snapshot.latestDeath()
                .filter(candidate -> candidate.dimensionId().equals(dimension));
        int normalLimit = limit - (death.isPresent() ? 1 : 0);
        PriorityQueue<SpatialMarker> nearest = new PriorityQueue<>(
                Comparator.comparingDouble(SpatialMarker::distanceSquared).reversed()
        );
        for (Waypoint waypoint : snapshot.waypoints()) {
            if (!waypoint.visible() || !waypoint.dimensionId().equals(dimension)) {
                continue;
            }
            double candidateDistance = threeDimensional
                    ? distanceSquared(
                            waypoint.x(), waypoint.y(), waypoint.z(),
                            player.x(), player.y(), player.z()
                    )
                    : distanceSquared(waypoint.x(), waypoint.z(), player.x(), player.z());
            SpatialMarker marker = new SpatialMarker(
                    waypoint.x(), waypoint.y(), waypoint.z(), argb(waypoint.colorRgb()), waypoint.iconId(), false,
                    candidateDistance
            );
            offerNearest(nearest, marker, normalLimit);
        }
        ArrayList<SpatialMarker> result = new ArrayList<>(nearest);
        death.ifPresent(point -> result.add(new SpatialMarker(
                point.x(), point.y(), point.z(), 0xFFEB5757, "minecraft_map:death", true,
                threeDimensional
                        ? distanceSquared(
                                point.x(), point.y(), point.z(),
                                player.x(), player.y(), player.z()
                        )
                        : distanceSquared(point.x(), point.z(), player.x(), player.z())
        )));
        result.sort(Comparator.comparingDouble(SpatialMarker::distanceSquared));
        return List.copyOf(result);
    }

    private static void offerNearest(PriorityQueue<SpatialMarker> nearest, SpatialMarker marker, int limit) {
        if (limit <= 0) {
            return;
        }
        if (nearest.size() < limit) {
            nearest.add(marker);
        } else if (nearest.element().distanceSquared() > marker.distanceSquared()) {
            nearest.remove();
            nearest.add(marker);
        }
    }

    private void clearSpatialMarkerCache() {
        spatialWaypointRevision = Long.MIN_VALUE;
        spatialDimension = null;
        spatialPlayerChunkX = Integer.MIN_VALUE;
        spatialPlayerChunkZ = Integer.MIN_VALUE;
        spatialMarkers = List.of();
        worldSpatialWaypointRevision = Long.MIN_VALUE;
        worldSpatialDimension = null;
        worldPlayerChunkX = Integer.MIN_VALUE;
        worldPlayerSectionY = Integer.MIN_VALUE;
        worldPlayerChunkZ = Integer.MIN_VALUE;
        worldSpatialMarkers = List.of();
        cachedHudMarkers = List.of();
        cachedWorldMarkers = List.of();
    }

    private List<MapUiModel.DimensionOption> dimensionOptions(String active, String current) {
        LinkedHashSet<String> dimensions = new LinkedHashSet<>();
        dimensions.add(current);
        dimensions.add(active);
        dimensions.addAll(knownDimensions);
        dimensions.add(MapLayerPolicy.OVERWORLD);
        dimensions.add(MapLayerPolicy.NETHER);
        dimensions.add(MapLayerPolicy.END);
        return dimensions.stream().map(id -> new MapUiModel.DimensionOption(
                id,
                dimensionTranslationKey(id),
                true,
                Optional.empty()
        )).toList();
    }

    private void rememberDimension(String dimension) {
        if (knownDimensions.contains(dimension) || knownDimensions.size() < MAX_KNOWN_DIMENSIONS) {
            knownDimensions.add(dimension);
        }
    }

    private List<MapUiModel.LayerOption> layerOptions(MapLayer current) {
        return automaticLayerOptions(current);
    }

    static List<MapUiModel.LayerOption> automaticLayerOptions(MapLayer current) {
        Objects.requireNonNull(current, "current");
        boolean cave = current.kind() == MapLayer.Kind.CAVE;
        MapUiModel.LayerSelection selection = new MapUiModel.LayerSelection(
                cave ? MapUiModel.LayerSelectionMode.FOLLOW_PLAYER : MapUiModel.LayerSelectionMode.SURFACE,
                current
        );
        return List.of(new MapUiModel.LayerOption(
                selection,
                cave
                        ? "screen.minecraft_map.layer.automatic_cave"
                        : "screen.minecraft_map.layer.automatic_surface",
                cave
                        ? List.of(String.valueOf(current.minimumY()), String.valueOf(current.maximumY()))
                        : List.of(),
                true,
                false,
                Optional.of("screen.minecraft_map.layer.disabled.automatic")
        ));
    }

    private List<MapUiModel.SettingEntry> settingEntries(MapConfig config, SessionSnapshot snapshot) {
        List<MapUiModel.SettingEntry> entries = new ArrayList<>();
        if (recoveryRequired() || snapshot.recoveryPending()) {
            entries.add(action(SETTING_RECOVERY, MapUiModel.SettingsCategory.GENERAL));
        }
        entries.add(toggle(SETTING_FAIR_PLAY, MapUiModel.SettingsCategory.GENERAL, config.fairPlayMode(), true));
        entries.add(toggle(SETTING_PRIVACY, MapUiModel.SettingsCategory.GENERAL, config.privacyMode(), true));
        entries.add(toggle(SETTING_REDUCED_MOTION, MapUiModel.SettingsCategory.GENERAL, config.reducedMotion(), true));
        entries.add(action(SETTING_LANGUAGE, MapUiModel.SettingsCategory.GENERAL));
        entries.add(action(SETTING_PROFILES, MapUiModel.SettingsCategory.GENERAL));
        ConnectionDisplay connection = connectionDisplay(config.privacyMode());
        entries.add(connection.nameTranslationKey()
                ? readOnlyTranslated(SETTING_SERVER_NAME, MapUiModel.SettingsCategory.GENERAL, connection.name())
                : readOnlyLiteral(SETTING_SERVER_NAME, MapUiModel.SettingsCategory.GENERAL, connection.name()));
        entries.add(connection.addressTranslationKey()
                ? readOnlyTranslated(SETTING_SERVER_ADDRESS, MapUiModel.SettingsCategory.GENERAL, connection.address())
                : readOnlyLiteral(SETTING_SERVER_ADDRESS, MapUiModel.SettingsCategory.GENERAL, connection.address()));

        MapConfig.MinimapSettings minimap = config.minimap();
        entries.add(toggle(SETTING_MINIMAP_ENABLED, MapUiModel.SettingsCategory.MINIMAP, minimap.enabled(), true));
        entries.add(choice(SETTING_MINIMAP_SHAPE, MapUiModel.SettingsCategory.MINIMAP,
                minimap.shape().serializedName(), "square", "circle"));
        entries.add(choice(SETTING_MINIMAP_CORNER, MapUiModel.SettingsCategory.MINIMAP,
                minimap.corner().serializedName(),
                "top_left", "top_center", "top_right", "bottom_left", "bottom_center", "bottom_right"));
        entries.add(range(SETTING_MINIMAP_SIZE, MapUiModel.SettingsCategory.MINIMAP, minimap.size(),
                MapConfig.MIN_MINIMAP_SIZE, MapConfig.MAX_MINIMAP_SIZE, MapConfig.MINIMAP_SIZE_STEP));
        entries.add(range(SETTING_MINIMAP_MARGIN, MapUiModel.SettingsCategory.MINIMAP, minimap.margin(), 0, 64, 1));
        entries.add(range(SETTING_MINIMAP_ZOOM, MapUiModel.SettingsCategory.MINIMAP, minimap.zoom(),
                MapConfig.MIN_MINIMAP_ZOOM, MapConfig.MAX_MINIMAP_ZOOM, MapConfig.MINIMAP_ZOOM_STEP));
        entries.add(choice(SETTING_MINIMAP_ORIENTATION, MapUiModel.SettingsCategory.MINIMAP,
                minimap.orientation().serializedName(), "north_fixed", "player_rotated"));
        entries.add(toggle(SETTING_MINIMAP_BORDER, MapUiModel.SettingsCategory.MINIMAP, minimap.border(), true));
        entries.add(range(SETTING_MINIMAP_OPACITY, MapUiModel.SettingsCategory.MINIMAP, minimap.opacity(), 0.25, 1.0, 0.05));
        entries.add(toggle(SETTING_MINIMAP_COORDINATES, MapUiModel.SettingsCategory.MINIMAP, minimap.showCoordinates(), true));
        entries.add(toggle(SETTING_MINIMAP_CARDINALS, MapUiModel.SettingsCategory.MINIMAP, minimap.showCardinals(), true));
        entries.add(toggle(SETTING_MINIMAP_BIOME, MapUiModel.SettingsCategory.MINIMAP, minimap.showBiome(), true));
        entries.add(toggle(SETTING_MINIMAP_HEIGHT, MapUiModel.SettingsCategory.MINIMAP, minimap.showHeight(), true));
        entries.add(toggle(SETTING_MINIMAP_CHUNKS, MapUiModel.SettingsCategory.MINIMAP, minimap.showChunkBoundaries(), true));
        entries.add(toggle(SETTING_MINIMAP_WAYPOINT_DISTANCE, MapUiModel.SettingsCategory.MINIMAP,
                minimap.showWaypointDistance(), true));
        entries.add(range(SETTING_MINIMAP_GUI_SCALE, MapUiModel.SettingsCategory.MINIMAP, minimap.guiScale(), 0.5, 4.0, 0.25));

        MapConfig.WorldMapSettings world = config.worldMap();
        String settingsDimension = snapshot.dimensionId().orElse(MapLayerPolicy.OVERWORLD);
        MapConfig.DimensionLayerMode currentLayerMode = MapLayerPolicy.persistedMode(settingsDimension, config);
        boolean caveDimension = MapLayerPolicy.OVERWORLD.equals(settingsDimension)
                || MapLayerPolicy.NETHER.equals(settingsDimension);
        boolean caveEnabled = currentLayerMode != MapConfig.DimensionLayerMode.SURFACE;
        boolean followsPlayer = currentLayerMode == MapConfig.DimensionLayerMode.FOLLOW_PLAYER;
        entries.add(range(SETTING_WORLD_ZOOM, MapUiModel.SettingsCategory.WORLD_MAP,
                world.defaultZoom(), 1.0 / 32.0, 8.0, 1.0 / 32.0));
        entries.add(toggle(SETTING_WORLD_CAVE, MapUiModel.SettingsCategory.WORLD_MAP,
                caveEnabled,
                MapLayerPolicy.OVERWORLD.equals(settingsDimension) && !config.fairPlayMode()));
        entries.add(toggle(SETTING_WORLD_SLICE_FOLLOWS, MapUiModel.SettingsCategory.WORLD_MAP,
                followsPlayer,
                caveDimension && caveEnabled && !config.fairPlayMode()));
        entries.add(range(SETTING_WORLD_SLICE_LAYER, MapUiModel.SettingsCategory.WORLD_MAP,
                MapLayerPolicy.lockedLayer(settingsDimension, config),
                -8,
                24,
                1,
                caveDimension && caveEnabled && !config.fairPlayMode() && !followsPlayer));
        entries.add(choice(SETTING_RENDERING_MODE, MapUiModel.SettingsCategory.WORLD_MAP,
                config.renderingMode().serializedName(), "detailed", "fast"));

        entries.add(toggle(SETTING_RADAR_ENABLED, MapUiModel.SettingsCategory.ENTITY_RADAR,
                config.entityRadarEnabled(), !config.fairPlayMode()));
        entries.add(range(SETTING_RADAR_RANGE, MapUiModel.SettingsCategory.ENTITY_RADAR,
                config.radarRangeBlocks(), MapConfig.MIN_RADAR_RANGE, MapConfig.MAX_RADAR_RANGE, 8,
                !config.fairPlayMode()));
        entries.add(radarFilter(SETTING_RADAR_FILTER, config.radar().excludedEntityTypeIds(),
                !config.fairPlayMode()));
        entries.add(toggle(SETTING_WAYPOINT_BEACON, MapUiModel.SettingsCategory.WAYPOINTS,
                config.waypoints().beaconEnabled(), true));
        entries.add(toggle(SETTING_WAYPOINT_EDGE, MapUiModel.SettingsCategory.WAYPOINTS,
                config.waypoints().edgeIndicatorEnabled(), true));
        entries.add(choice(SETTING_WAYPOINT_DEFAULT_GROUP, MapUiModel.SettingsCategory.WAYPOINTS,
                config.waypoints().defaultGroup(), "general", "base", "resources", "danger"));
        entries.add(choice(SETTING_WAYPOINT_DEFAULT_COLOR, MapUiModel.SettingsCategory.WAYPOINTS,
                waypointColorId(config.waypoints().defaultColorRgb()),
                "cyan", "blue", "green", "yellow", "red", "purple", "white"));
        entries.add(choice(SETTING_WAYPOINT_DEFAULT_ICON, MapUiModel.SettingsCategory.WAYPOINTS,
                waypointIconChoice(config.waypoints().defaultIconId()),
                "marker", "home", "chest", "portal", "danger"));
        entries.add(toggle(SETTING_WAYPOINT_TELEPORT_CONFIRMATION, MapUiModel.SettingsCategory.WAYPOINTS,
                config.waypoints().teleportConfirmation(), true));

        entries.add(choice(SETTING_PERFORMANCE_PRESET, MapUiModel.SettingsCategory.PERFORMANCE_STORAGE,
                config.performancePreset().serializedName(), "power_saving", "balanced", "high_response"));
        entries.add(range(SETTING_DISK_CACHE, MapUiModel.SettingsCategory.PERFORMANCE_STORAGE,
                config.diskCacheBytes() / MapConfig.MIB, MapConfig.MIN_DISK_CACHE_BYTES / MapConfig.MIB,
                MapConfig.MAX_DISK_CACHE_BYTES / MapConfig.MIB, 64));
        entries.add(range(SETTING_ACTIVE_CACHE, MapUiModel.SettingsCategory.PERFORMANCE_STORAGE,
                config.activeCacheBytes() / MapConfig.MIB, MapConfig.MIN_ACTIVE_CACHE_BYTES / MapConfig.MIB,
                MapConfig.MAX_ACTIVE_CACHE_BYTES / MapConfig.MIB, 32));

        entries.add(shortcut(SETTING_MAP_KEY, config.controls(), ShortcutAction.OPEN_WORLD_MAP));
        entries.add(shortcut(SETTING_SETTINGS_KEY, config.controls(), ShortcutAction.OPEN_SETTINGS));
        entries.add(shortcut(SETTING_COORDINATE_MANAGER_KEY, config.controls(),
                ShortcutAction.OPEN_COORDINATE_MANAGER));
        entries.add(shortcut(SETTING_MINIMAP_ZOOM_IN_KEY, config.controls(), ShortcutAction.MINIMAP_ZOOM_IN));
        entries.add(shortcut(SETTING_MINIMAP_ZOOM_OUT_KEY, config.controls(), ShortcutAction.MINIMAP_ZOOM_OUT));
        entries.add(shortcut(SETTING_MINIMAP_FRAME_GROW_KEY, config.controls(), ShortcutAction.MINIMAP_FRAME_GROW));
        entries.add(shortcut(SETTING_MINIMAP_FRAME_SHRINK_KEY, config.controls(), ShortcutAction.MINIMAP_FRAME_SHRINK));
        boolean recoveryBlocked = recoveryRequired() || snapshot.recoveryPending();
        boolean stateBlocked = !snapshot.active();
        if (recoveryBlocked || stateBlocked) {
            String disabledReason = recoveryBlocked
                    ? "screen.minecraft_map.setting.disabled.recovery_required"
                    : "screen.minecraft_map.action.disabled.disconnected";
            return entries.stream()
                    .map(entry -> SETTING_RECOVERY.equals(entry.id())
                            || SETTING_LANGUAGE.equals(entry.id())
                            || (SETTING_PROFILES.equals(entry.id()) && !stateBlocked)
                            || entry.kind() == MapUiModel.SettingKind.READ_ONLY
                            ? entry
                            : disabledForState(entry, disabledReason))
                    .toList();
        }
        return List.copyOf(entries);
    }

    private MapConfig configFromDraft(MapUiModel.SettingsDraft draft, MapConfig fallback) {
        MapConfig.MinimapSettings oldMinimap = fallback.minimap();
        MapConfig.MinimapSettings minimap = new MapConfig.MinimapSettings(
                toggleValue(draft, SETTING_MINIMAP_ENABLED, oldMinimap.enabled()),
                enumValue(MapConfig.MinimapShape.values(), choiceValue(draft, SETTING_MINIMAP_SHAPE,
                        oldMinimap.shape().serializedName()), MapConfig.MinimapShape::serializedName, oldMinimap.shape()),
                enumValue(MapConfig.MinimapCorner.values(), choiceValue(draft, SETTING_MINIMAP_CORNER,
                        oldMinimap.corner().serializedName()), MapConfig.MinimapCorner::serializedName, oldMinimap.corner()),
                roundedRange(draft, SETTING_MINIMAP_SIZE, oldMinimap.size()),
                roundedRange(draft, SETTING_MINIMAP_MARGIN, oldMinimap.margin()),
                rangeValue(draft, SETTING_MINIMAP_ZOOM, oldMinimap.zoom()),
                enumValue(MapConfig.MinimapOrientation.values(), choiceValue(draft, SETTING_MINIMAP_ORIENTATION,
                                oldMinimap.orientation().serializedName()),
                        MapConfig.MinimapOrientation::serializedName, oldMinimap.orientation()),
                toggleValue(draft, SETTING_MINIMAP_BORDER, oldMinimap.border()),
                rangeValue(draft, SETTING_MINIMAP_OPACITY, oldMinimap.opacity()),
                toggleValue(draft, SETTING_MINIMAP_COORDINATES, oldMinimap.showCoordinates()),
                toggleValue(draft, SETTING_MINIMAP_CARDINALS, oldMinimap.showCardinals()),
                toggleValue(draft, SETTING_MINIMAP_BIOME, oldMinimap.showBiome()),
                toggleValue(draft, SETTING_MINIMAP_HEIGHT, oldMinimap.showHeight()),
                toggleValue(draft, SETTING_MINIMAP_CHUNKS, oldMinimap.showChunkBoundaries()),
                toggleValue(draft, SETTING_MINIMAP_WAYPOINT_DISTANCE, oldMinimap.showWaypointDistance()),
                rangeValue(draft, SETTING_MINIMAP_GUI_SCALE, oldMinimap.guiScale())
        );
        MapConfig.WorldMapSettings oldWorld = fallback.worldMap();
        boolean caveModeManuallyEnabled = toggleValue(
                draft,
                SETTING_WORLD_CAVE,
                oldWorld.caveModeManuallyEnabled()
        );
        boolean sliceFollowsPlayer = toggleValue(
                draft,
                SETTING_WORLD_SLICE_FOLLOWS,
                oldWorld.sliceFollowsPlayer()
        );
        int lockedSliceLayer = roundedRange(draft, SETTING_WORLD_SLICE_LAYER, oldWorld.lockedSliceLayer());
        Map<String, MapConfig.DimensionView> dimensionViews = new LinkedHashMap<>(oldWorld.dimensionViews());
        if (client.world != null) {
            String dimensionId = client.world.getRegistryKey().getValue().toString();
            MapConfig.DimensionLayerMode layerMode = settingsLayerMode(
                    dimensionId,
                    caveModeManuallyEnabled,
                    sliceFollowsPlayer
            );
            MapConfig.DimensionView existing = dimensionViews.getOrDefault(
                    dimensionId,
                    new MapConfig.DimensionView(
                            client.player == null ? 0.0D : client.player.getX(),
                            client.player == null ? 0.0D : client.player.getZ(),
                            oldWorld.defaultZoom(),
                            oldWorld.lockedSliceLayer(),
                            MapLayerPolicy.persistedMode(dimensionId, fallback)
                    )
            );
            int dimensionLayer = layerMode == MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                    && client.player != null
                    ? MapLayer.caveAt(client.player.getBlockY()).index()
                    : lockedSliceLayer;
            dimensionViews.put(dimensionId, new MapConfig.DimensionView(
                    existing.centerX(),
                    existing.centerZ(),
                    existing.zoom(),
                    dimensionLayer,
                    layerMode
            ));
        }
        MapConfig.WorldMapSettings world = new MapConfig.WorldMapSettings(
                rangeValue(draft, SETTING_WORLD_ZOOM, oldWorld.defaultZoom()),
                client.world == null ? caveModeManuallyEnabled : oldWorld.caveModeManuallyEnabled(),
                client.world == null ? sliceFollowsPlayer : oldWorld.sliceFollowsPlayer(),
                client.world == null ? lockedSliceLayer : oldWorld.lockedSliceLayer(),
                dimensionViews
        );
        MapConfig.RadarSettings radar = new MapConfig.RadarSettings(
                toggleValue(draft, SETTING_RADAR_ENABLED, fallback.entityRadarEnabled()),
                roundedRange(draft, SETTING_RADAR_RANGE, fallback.radarRangeBlocks()),
                radarFilterValue(draft, SETTING_RADAR_FILTER, fallback.radar().excludedEntityTypeIds())
        );
        MapConfig.WaypointSettings waypoints = new MapConfig.WaypointSettings(
                toggleValue(draft, SETTING_WAYPOINT_BEACON, fallback.waypoints().beaconEnabled()),
                toggleValue(draft, SETTING_WAYPOINT_EDGE, fallback.waypoints().edgeIndicatorEnabled()),
                choiceValue(draft, SETTING_WAYPOINT_DEFAULT_GROUP, fallback.waypoints().defaultGroup()),
                waypointColorRgb(choiceValue(
                        draft,
                        SETTING_WAYPOINT_DEFAULT_COLOR,
                        waypointColorId(fallback.waypoints().defaultColorRgb())
                )),
                waypointIconId(choiceValue(
                        draft,
                        SETTING_WAYPOINT_DEFAULT_ICON,
                        waypointIconChoice(fallback.waypoints().defaultIconId())
                )),
                toggleValue(
                        draft,
                        SETTING_WAYPOINT_TELEPORT_CONFIRMATION,
                        fallback.waypoints().teleportConfirmation()
                )
        );
        MapConfig.RenderingMode rendering = enumValue(
                MapConfig.RenderingMode.values(),
                choiceValue(draft, SETTING_RENDERING_MODE, fallback.renderingMode().serializedName()),
                MapConfig.RenderingMode::serializedName,
                fallback.renderingMode()
        );
        PerformancePreset preset = enumValue(
                PerformancePreset.values(),
                choiceValue(draft, SETTING_PERFORMANCE_PRESET, fallback.performancePreset().serializedName()),
                PerformancePreset::serializedName,
                fallback.performancePreset()
        );
        MapConfig.PerformanceSettings performance = new MapConfig.PerformanceSettings(
                preset,
                Math.multiplyExact((long) roundedRange(draft, SETTING_DISK_CACHE,
                        fallback.diskCacheBytes() / MapConfig.MIB), MapConfig.MIB),
                Math.multiplyExact((long) roundedRange(draft, SETTING_ACTIVE_CACHE,
                        fallback.activeCacheBytes() / MapConfig.MIB), MapConfig.MIB)
        );
        ShortcutBindings controls = controlsFromDraft(draft, fallback.controls());
        return new MapConfig(
                minimap, world, radar, waypoints, rendering, performance,
                toggleValue(draft, SETTING_FAIR_PLAY, fallback.fairPlayMode()),
                toggleValue(draft, SETTING_PRIVACY, fallback.privacyMode()),
                toggleValue(draft, SETTING_REDUCED_MOTION, fallback.reducedMotion()),
                fallback.serverRulesWarningShown(),
                controls
        );
    }

    private List<MapUiModel.DiagnosticMetric> diagnostics(SessionSnapshot snapshot) {
        List<MapUiModel.DiagnosticMetric> result = new ArrayList<>();
        ClientSessionEventBridge.PresentationState presentation = sessionEvents.presentationState();
        boolean rebuildRequired = presentation.status()
                == ClientSessionEventBridge.PresentationStatus.RECOVERY_REQUIRED;
        result.add(metric("active_tiles", snapshot.repository().activeTiles()));
        result.add(metric("active_mib", snapshot.repository().activeBytes() / MapConfig.MIB));
        result.add(metric("queued_loads", snapshot.repository().queuedLoads()));
        result.add(metric("queued_saves", snapshot.repository().queuedSaves()));
        result.add(metric("completed_saves", snapshot.repository().completedSaves()));
        result.add(metric("backup_recoveries", snapshot.repository().recoveries()));
        result.add(metric("dropped_loads", snapshot.repository().droppedLoads()));
        result.add(metric("dropped_saves", snapshot.repository().droppedSaves()));
        result.add(metric("pipeline_queue", snapshot.pipeline().queuedJobs()));
        result.add(metric("pipeline_dropped", snapshot.pipeline().droppedJobs()));
        result.add(metric("dirty_queue", snapshot.dirty().queuedChunks()));
        result.add(metric("dirty_overflow", snapshot.dirty().overflowedSignals()));
        result.add(metric("cave_layers", snapshot.trackedCaveLayers()));
        result.add(metric("schema_version", MapConstants.TILE_SCHEMA_VERSION));
        result.add(new MapUiModel.DiagnosticMetric(
                "screen.minecraft_map.diagnostic.recovery_state",
                rebuildRequired
                        ? "screen.minecraft_map.diagnostic.value.rebuild_required"
                        : snapshot.recoveryPending()
                        ? "screen.minecraft_map.diagnostic.value.recovery_pending"
                        : "screen.minecraft_map.diagnostic.value.healthy",
                List.of(),
                rebuildRequired || snapshot.recoveryPending()
                        ? MapUiModel.Status.STALE
                        : MapUiModel.Status.READY
        ));
        result.add(new MapUiModel.DiagnosticMetric(
                "screen.minecraft_map.diagnostic.mod_menu",
                FabricLoader.getInstance().isModLoaded("modmenu")
                        ? "screen.minecraft_map.diagnostic.value.installed"
                        : "screen.minecraft_map.diagnostic.value.not_installed",
                List.of(),
                MapUiModel.Status.READY
        ));
        String latestError = presentation.status() == ClientSessionEventBridge.PresentationStatus.FAILED
                ? presentation.stableCode()
                : snapshot.latestErrorCode();
        boolean hasLatestError = hasActualSessionError(latestError);
        result.add(new MapUiModel.DiagnosticMetric(
                "screen.minecraft_map.diagnostic.latest_error",
                !hasLatestError
                        ? "screen.minecraft_map.diagnostic.value.none"
                        : "screen.minecraft_map.diagnostic.value.error_code",
                !hasLatestError ? List.of() : List.of(latestError),
                !hasLatestError ? MapUiModel.Status.READY : MapUiModel.Status.ERROR
        ));
        return List.copyOf(result);
    }

    private static MapUiModel.DiagnosticMetric metric(String id, long value) {
        return new MapUiModel.DiagnosticMetric(
                "screen.minecraft_map.diagnostic." + id,
                "screen.minecraft_map.diagnostic.value.number",
                List.of(Long.toString(value)),
                MapUiModel.Status.READY
        );
    }

    private static MapUiModel.SettingEntry toggle(
            String id,
            MapUiModel.SettingsCategory category,
            boolean value,
            boolean enabled
    ) {
        return setting(id, category, MapUiModel.SettingKind.TOGGLE, new MapUiModel.ToggleValue(value),
                List.of(), 0, 0, 1, enabled);
    }

    private static MapUiModel.SettingEntry choice(
            String id,
            MapUiModel.SettingsCategory category,
            String value,
            String... choices
    ) {
        List<MapUiModel.SettingChoice> options = java.util.Arrays.stream(choices)
                .map(choice -> new MapUiModel.SettingChoice(
                        choice,
                        "screen.minecraft_map.setting." + id + ".choice." + choice,
                        true
                )).toList();
        return setting(id, category, MapUiModel.SettingKind.CHOICE, new MapUiModel.ChoiceValue(value),
                options, 0, 0, 1, true);
    }

    private static MapUiModel.SettingEntry range(
            String id,
            MapUiModel.SettingsCategory category,
            double value,
            double minimum,
            double maximum,
            double step
    ) {
        return range(id, category, value, minimum, maximum, step, true);
    }

    private static MapUiModel.SettingEntry range(
            String id,
            MapUiModel.SettingsCategory category,
            double value,
            double minimum,
            double maximum,
            double step,
            boolean enabled
    ) {
        return setting(id, category, MapUiModel.SettingKind.RANGE, new MapUiModel.RangeValue(value),
                List.of(), minimum, maximum, step, enabled);
    }

    private static MapUiModel.SettingEntry action(String id, MapUiModel.SettingsCategory category) {
        return setting(id, category, MapUiModel.SettingKind.ACTION,
                new MapUiModel.DisplayValue("screen.minecraft_map.value.dynamic"),
                List.of(), 0, 0, 1, true);
    }

    private static MapUiModel.SettingEntry radarFilter(String id, Set<String> excludedIds, boolean enabled) {
        return setting(id, MapUiModel.SettingsCategory.ENTITY_RADAR, MapUiModel.SettingKind.RADAR_FILTER,
                new MapUiModel.RadarFilterValue(excludedIds), List.of(), 0, 0, 1, enabled);
    }

    private static MapUiModel.SettingEntry shortcut(
            String id,
            ShortcutBindings bindings,
            ShortcutAction action
    ) {
        ShortcutBinding binding = bindings.binding(action);
        return setting(id, MapUiModel.SettingsCategory.CONTROLS, MapUiModel.SettingKind.SHORTCUT,
                new MapUiModel.ShortcutValue(binding.primaryKeyId(), binding.modifierKeyIds()),
                List.of(), 0, 0, 1, true);
    }

    private static MapUiModel.SettingEntry disabledForState(
            MapUiModel.SettingEntry entry,
            String disabledReasonKey
    ) {
        return new MapUiModel.SettingEntry(
                entry.id(),
                entry.category(),
                entry.labelKey(),
                entry.descriptionKey(),
                entry.kind(),
                entry.committedValue(),
                entry.choices(),
                entry.minimum(),
                entry.maximum(),
                entry.step(),
                false,
                Optional.of(disabledReasonKey)
        );
    }

    private static MapUiModel.SettingEntry readOnlyTranslated(
            String id,
            MapUiModel.SettingsCategory category,
            String valueKey
    ) {
        return setting(id, category, MapUiModel.SettingKind.READ_ONLY,
                MapUiModel.DisplayValue.translated(valueKey), List.of(), 0, 0, 1, false);
    }

    private static MapUiModel.SettingEntry readOnlyLiteral(
            String id,
            MapUiModel.SettingsCategory category,
            String value
    ) {
        return setting(id, category, MapUiModel.SettingKind.READ_ONLY,
                new MapUiModel.DisplayValue(value), List.of(), 0, 0, 1, false);
    }

    private static MapUiModel.SettingEntry setting(
            String id,
            MapUiModel.SettingsCategory category,
            MapUiModel.SettingKind kind,
            MapUiModel.SettingValue value,
            List<MapUiModel.SettingChoice> choices,
            double minimum,
            double maximum,
            double step,
            boolean enabled
    ) {
        return new MapUiModel.SettingEntry(
                id, category,
                "screen.minecraft_map.setting." + id + ".label",
                "screen.minecraft_map.setting." + id + ".description",
                kind, value, choices, minimum, maximum, step, enabled,
                enabled ? Optional.empty() : Optional.of("screen.minecraft_map.setting.disabled.current_mode")
        );
    }

    private ProfileUiModel.ProfileEntryView profileEntry(
            ProfileCatalogEntry profile,
            String selected,
            long activeCount,
            boolean recoveryPending,
            boolean actionPending
    ) {
        boolean isSelected = profile.manualProfileId().equals(selected);
        boolean archived = profile.archived();
        String displayName = profile.displayName().isBlank()
                ? I18n.translate("screen.minecraft_map.profile.default_name")
                : profile.displayName();
        ProfileUiModel.ActionAvailability recoveryDisabled = ProfileUiModel.ActionAvailability.disabled(
                "screen.minecraft_map.profile.disabled.recovery"
        );
        ProfileUiModel.ActionAvailability busyDisabled = ProfileUiModel.ActionAvailability.disabled(
                "screen.minecraft_map.profile.action.disabled.busy"
        );
        return new ProfileUiModel.ProfileEntryView(
                profile.manualProfileId(), displayName, isSelected, archived,
                actionPending ? busyDisabled
                        : recoveryPending ? recoveryDisabled : ProfileUiModel.ActionAvailability.available(),
                actionPending ? busyDisabled
                        : recoveryPending ? recoveryDisabled
                        : archived ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.archived")
                        : isSelected ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.selected")
                        : ProfileUiModel.ActionAvailability.available(),
                actionPending ? busyDisabled
                        : recoveryPending ? recoveryDisabled
                        : archived ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.archived")
                        : activeCount <= 1 ? ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.last_active")
                        : ProfileUiModel.ActionAvailability.available(),
                actionPending ? busyDisabled
                        : recoveryPending ? recoveryDisabled
                        : archived ? ProfileUiModel.ActionAvailability.available()
                        : ProfileUiModel.ActionAvailability.disabled("screen.minecraft_map.profile.disabled.active")
        );
    }

    private MapUiModel.Status presentationStatus(SessionSnapshot snapshot) {
        if (snapshot.active()) {
            return snapshot.recoveryPending() ? MapUiModel.Status.STALE : MapUiModel.Status.READY;
        }
        return switch (sessionEvents.presentationState().status()) {
            case OPEN -> MapUiModel.Status.READY;
            case OPENING -> MapUiModel.Status.LOADING;
            case RECOVERY_REQUIRED -> MapUiModel.Status.STALE;
            case FAILED -> MapUiModel.Status.ERROR;
            case DISCONNECTED -> MapUiModel.Status.DISABLED;
        };
    }

    private Optional<MapUiModel.Message> statusMessage(SessionSnapshot snapshot) {
        if (!snapshot.active()) {
            ClientSessionEventBridge.PresentationState state = sessionEvents.presentationState();
            return switch (state.status()) {
                case OPEN -> Optional.empty();
                case OPENING -> Optional.of(MapUiModel.Message.of("screen.minecraft_map.status.opening"));
                case RECOVERY_REQUIRED -> Optional.of(MapUiModel.Message.of(
                        "screen.minecraft_map.status.rebuild_required"
                ));
                case FAILED -> Optional.of(MapUiModel.Message.of(
                        "screen.minecraft_map.status.open_failed",
                        state.stableCode()
                ));
                case DISCONNECTED -> Optional.of(MapUiModel.Message.of(
                        "screen.minecraft_map.status.disconnected"
                ));
            };
        }
        if (snapshot.recoveryPending()) {
            return Optional.of(MapUiModel.Message.of("screen.minecraft_map.status.recovery_pending"));
        }
        if (hasActualSessionError(snapshot.latestErrorCode())) {
            return Optional.of(MapUiModel.Message.of(
                    "screen.minecraft_map.status.degraded",
                    snapshot.latestErrorCode()
            ));
        }
        return Optional.empty();
    }

    static boolean hasActualSessionError(String stableCode) {
        Objects.requireNonNull(stableCode, "stableCode");
        return !stableCode.isBlank()
                && !SessionErrorCode.NONE.stableCode().equals(stableCode);
    }

    private static long revision(SessionSnapshot snapshot) {
        long revision = snapshot.generation() * 31L + snapshot.pipeline().processedJobs();
        revision = revision * 31L + snapshot.stateRevision();
        return revision & Long.MAX_VALUE;
    }

    private static MapUiModel.Viewport initialViewport(
            MapConfig config,
            String dimension,
            SessionSnapshot.PlayerPosition player
    ) {
        MapConfig.DimensionView saved = config.worldMap().dimensionViews().get(dimension);
        if (saved != null) {
            return new MapUiModel.Viewport(saved.centerX(), saved.centerZ(), blocksPerPixel(saved.zoom()));
        }
        return new MapUiModel.Viewport(
                player.x(), player.z(), blocksPerPixel(config.worldMap().defaultZoom())
        );
    }

    private static MapConfig withDimensionView(MapConfig config, PendingViewport pending) {
        Map<String, MapConfig.DimensionView> views = new LinkedHashMap<>(config.worldMap().dimensionViews());
        if (!views.containsKey(pending.dimensionId()) && views.size() >= MAX_KNOWN_DIMENSIONS) {
            return config;
        }
        MapConfig.WorldMapSettings world = config.worldMap();
        MapConfig.DimensionView existing = views.get(pending.dimensionId());
        int lockedSliceLayer = pending.layer().kind() == MapLayer.Kind.CAVE
                ? pending.layer().index()
                : existing == null ? world.lockedSliceLayer() : existing.lockedSliceLayer();
        MapConfig.DimensionLayerMode layerMode = existing == null
                ? MapLayerPolicy.persistedMode(pending.dimensionId(), config)
                : existing.layerMode();
        views.put(pending.dimensionId(), new MapConfig.DimensionView(
                pending.viewport().centerX(),
                pending.viewport().centerZ(),
                zoomFromBlocksPerPixel(pending.viewport().blocksPerPixel()),
                lockedSliceLayer,
                layerMode
        ));
        return withWorldMap(config, new MapConfig.WorldMapSettings(
                world.defaultZoom(), world.caveModeManuallyEnabled(), world.sliceFollowsPlayer(),
                world.lockedSliceLayer(), views
        ));
    }

    private static MapConfig withWorldMap(MapConfig config, MapConfig.WorldMapSettings world) {
        return new MapConfig(
                config.minimap(), world, config.radar(), config.waypoints(),
                config.renderingMode(), config.performance(), config.fairPlayMode(),
                config.privacyMode(), config.reducedMotion(), config.serverRulesWarningShown(),
                config.controls()
        );
    }

    private MapConfig withDimensionSelection(
            MapConfig config,
            String dimension,
            MapUiModel.LayerSelection selection
    ) {
        MapConfig.WorldMapSettings world = config.worldMap();
        Map<String, MapConfig.DimensionView> views = new LinkedHashMap<>(world.dimensionViews());
        if (!views.containsKey(dimension) && views.size() >= MAX_KNOWN_DIMENSIONS) {
            return config;
        }
        MapConfig.DimensionView existing = views.get(dimension);
        MapLayer layer = selection.layer();
        MapUiModel.Viewport viewport = viewports.get(viewportKey(dimension, layer));
        double centerX = viewport != null ? viewport.centerX() : existing == null ? 0.0D : existing.centerX();
        double centerZ = viewport != null ? viewport.centerZ() : existing == null ? 0.0D : existing.centerZ();
        double zoom = viewport != null
                ? zoomFromBlocksPerPixel(viewport.blocksPerPixel())
                : existing == null ? world.defaultZoom() : existing.zoom();
        int lockedLayer = layer.kind() == MapLayer.Kind.CAVE
                ? layer.index()
                : existing == null ? world.lockedSliceLayer() : existing.lockedSliceLayer();
        views.put(dimension, new MapConfig.DimensionView(
                centerX,
                centerZ,
                zoom,
                lockedLayer,
                configLayerMode(selection.mode())
        ));
        return withWorldMap(config, new MapConfig.WorldMapSettings(
                world.defaultZoom(), world.caveModeManuallyEnabled(), world.sliceFollowsPlayer(),
                world.lockedSliceLayer(), views
        ));
    }

    private static MapConfig withLegacyLayerSelection(
            MapConfig config,
            String dimension,
            MapUiModel.LayerSelection selection
    ) {
        MapConfig.WorldMapSettings world = config.worldMap();
        boolean caveModeManuallyEnabled = MapLayerPolicy.OVERWORLD.equals(dimension)
                ? selection.mode() != MapUiModel.LayerSelectionMode.SURFACE
                : world.caveModeManuallyEnabled();
        boolean sliceFollowsPlayer = MapLayerPolicy.NETHER.equals(dimension)
                ? selection.mode() == MapUiModel.LayerSelectionMode.FOLLOW_PLAYER
                : world.sliceFollowsPlayer();
        int lockedSliceLayer = selection.mode() == MapUiModel.LayerSelectionMode.LOCKED_SLICE
                ? selection.layer().index()
                : world.lockedSliceLayer();
        return withWorldMap(config, new MapConfig.WorldMapSettings(
                world.defaultZoom(),
                caveModeManuallyEnabled,
                sliceFollowsPlayer,
                lockedSliceLayer,
                world.dimensionViews()
        ));
    }

    private static MapConfig.DimensionLayerMode settingsLayerMode(
            String dimension,
            boolean caveModeManuallyEnabled,
            boolean sliceFollowsPlayer
    ) {
        if (MapLayerPolicy.END.equals(dimension)
                || !MapLayerPolicy.OVERWORLD.equals(dimension)
                && !MapLayerPolicy.NETHER.equals(dimension)) {
            return MapConfig.DimensionLayerMode.SURFACE;
        }
        if (MapLayerPolicy.OVERWORLD.equals(dimension) && !caveModeManuallyEnabled) {
            return MapConfig.DimensionLayerMode.SURFACE;
        }
        return sliceFollowsPlayer
                ? MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                : MapConfig.DimensionLayerMode.LOCKED_SLICE;
    }

    private static MapConfig.DimensionLayerMode configLayerMode(
            MapUiModel.LayerSelectionMode mode
    ) {
        return switch (mode) {
            case SURFACE -> MapConfig.DimensionLayerMode.SURFACE;
            case FOLLOW_PLAYER -> MapConfig.DimensionLayerMode.FOLLOW_PLAYER;
            case LOCKED_SLICE -> MapConfig.DimensionLayerMode.LOCKED_SLICE;
        };
    }

    private static List<MapUiModel.WaypointOption> colorOptions() {
        return List.of(
                option("cyan", "color.cyan", 0xFF35CFF2),
                option("blue", "color.blue", 0xFF4A90FF),
                option("green", "color.green", 0xFF57C96B),
                option("yellow", "color.yellow", 0xFFF2C94C),
                option("red", "color.red", 0xFFEB5757),
                option("purple", "color.purple", 0xFF9B6DFF),
                option("white", "color.white", 0xFFFFFFFF)
        );
    }

    private static List<MapUiModel.WaypointOption> iconOptions() {
        return List.of(
                option(DEFAULT_ICON, "icon.marker", 0xFFFFFFFF),
                option("minecraft_map:home", "icon.home", 0xFFFFFFFF),
                option("minecraft_map:chest", "icon.chest", 0xFFFFFFFF),
                option("minecraft_map:portal", "icon.portal", 0xFFFFFFFF),
                option("minecraft_map:danger", "icon.danger", 0xFFFFFFFF),
                option("minecraft_map:death", "icon.death", 0xFFFFFFFF)
        );
    }

    private static List<MapUiModel.WaypointOption> groupOptions(List<WaypointGroup> customGroups) {
        ArrayList<MapUiModel.WaypointOption> options = new ArrayList<>(4 + customGroups.size());
        options.add(option(DEFAULT_GROUP, "group.general", 0xFFFFFFFF));
        options.add(option("base", "group.base", 0xFFFFFFFF));
        options.add(option("resources", "group.resources", 0xFFFFFFFF));
        options.add(option("danger", "group.danger", 0xFFFFFFFF));
        customGroups.stream()
                .sorted(Comparator.comparing(WaypointGroup::displayName, String.CASE_INSENSITIVE_ORDER))
                .map(group -> new MapUiModel.WaypointOption(
                        group.id(),
                        "screen.minecraft_map.waypoint.option.group.custom",
                        0xFFFFFFFF,
                        Optional.of(group.displayName()),
                        true
                ))
                .forEach(options::add);
        return List.copyOf(options);
    }

    private static MapUiModel.WaypointOption option(String id, String suffix, int color) {
        return new MapUiModel.WaypointOption(id, "screen.minecraft_map.waypoint.option." + suffix, color);
    }


    private static Set<UUID> normalWaypointIds(Set<UUID> requested, SessionSnapshot snapshot) {
        LinkedHashSet<UUID> normal = new LinkedHashSet<>(requested);
        snapshot.latestDeath().ifPresent(death -> normal.remove(deathId(snapshot, death)));
        return Set.copyOf(normal);
    }

    private static UUID deathId(SessionSnapshot snapshot, DeathPoint death) {
        String value = "death:" + snapshot.profileId().orElse("unavailable") + ':' + death.diedAtEpochMillis();
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Waypoint deathAsWaypoint(DeathPoint death) {
        return new Waypoint(
                UUID.nameUUIDFromBytes(("virtual-death:" + death.diedAtEpochMillis()).getBytes(StandardCharsets.UTF_8)),
                "death", 0xEB5757, "minecraft_map:death", "danger", death.dimensionId(),
                death.x(), death.y(), death.z(), true, death.diedAtEpochMillis()
        );
    }

    private static String dimensionTranslationKey(String id) {
        return switch (id) {
            case MapLayerPolicy.OVERWORLD -> "screen.minecraft_map.dimension.overworld";
            case MapLayerPolicy.NETHER -> "screen.minecraft_map.dimension.nether";
            case MapLayerPolicy.END -> "screen.minecraft_map.dimension.end";
            default -> "screen.minecraft_map.dimension.other";
        };
    }

    private static boolean toggleValue(MapUiModel.SettingsDraft draft, String id, boolean fallback) {
        MapUiModel.SettingValue value = draft.values().get(id);
        return value instanceof MapUiModel.ToggleValue toggle ? toggle.enabled() : fallback;
    }

    private static double rangeValue(MapUiModel.SettingsDraft draft, String id, double fallback) {
        MapUiModel.SettingValue value = draft.values().get(id);
        return value instanceof MapUiModel.RangeValue range && Double.isFinite(range.value())
                ? range.value() : fallback;
    }

    private static int roundedRange(MapUiModel.SettingsDraft draft, String id, double fallback) {
        return (int) Math.round(rangeValue(draft, id, fallback));
    }

    private static String choiceValue(MapUiModel.SettingsDraft draft, String id, String fallback) {
        MapUiModel.SettingValue value = draft.values().get(id);
        return value instanceof MapUiModel.ChoiceValue choice ? choice.id() : fallback;
    }

    private static Set<String> radarFilterValue(
            MapUiModel.SettingsDraft draft,
            String id,
            Set<String> fallback
    ) {
        MapUiModel.SettingValue value = draft.values().get(id);
        return value instanceof MapUiModel.RadarFilterValue filter
                ? filter.excludedEntityTypeIds()
                : fallback;
    }

    private static ShortcutBindings controlsFromDraft(
            MapUiModel.SettingsDraft draft,
            ShortcutBindings fallback
    ) {
        EnumMap<ShortcutAction, ShortcutBinding> result = new EnumMap<>(ShortcutAction.class);
        result.putAll(fallback.asMap());
        for (ShortcutAction action : ShortcutAction.values()) {
            MapUiModel.SettingValue value = draft.values().get(shortcutSettingId(action));
            if (!(value instanceof MapUiModel.ShortcutValue shortcut)) {
                continue;
            }
            ShortcutBinding binding = new ShortcutBinding(
                    shortcut.primaryKeyId(),
                    shortcut.modifierKeyIds()
            );
            result.put(action, binding);
        }
        return new ShortcutBindings(result);
    }

    private static String shortcutSettingId(ShortcutAction action) {
        return switch (action) {
            case OPEN_WORLD_MAP -> SETTING_MAP_KEY;
            case OPEN_SETTINGS -> SETTING_SETTINGS_KEY;
            case OPEN_COORDINATE_MANAGER -> SETTING_COORDINATE_MANAGER_KEY;
            case MINIMAP_ZOOM_IN -> SETTING_MINIMAP_ZOOM_IN_KEY;
            case MINIMAP_ZOOM_OUT -> SETTING_MINIMAP_ZOOM_OUT_KEY;
            case MINIMAP_FRAME_GROW -> SETTING_MINIMAP_FRAME_GROW_KEY;
            case MINIMAP_FRAME_SHRINK -> SETTING_MINIMAP_FRAME_SHRINK_KEY;
        };
    }

    private static String waypointColorId(int colorRgb) {
        return switch (colorRgb & 0xFFFFFF) {
            case 0x35CFF2 -> "cyan";
            case 0x4A90FF -> "blue";
            case 0x57C96B -> "green";
            case 0xF2C94C -> "yellow";
            case 0xEB5757 -> "red";
            case 0x9B6DFF -> "purple";
            case 0xFFFFFF -> "white";
            default -> "cyan";
        };
    }

    private static int waypointColorRgb(String colorId) {
        return switch (colorId) {
            case "blue" -> 0x4A90FF;
            case "green" -> 0x57C96B;
            case "yellow" -> 0xF2C94C;
            case "red" -> 0xEB5757;
            case "purple" -> 0x9B6DFF;
            case "white" -> 0xFFFFFF;
            default -> 0x35CFF2;
        };
    }

    private static String waypointIconChoice(String iconId) {
        String prefix = "minecraft_map:";
        return iconId.startsWith(prefix) ? iconId.substring(prefix.length()) : "marker";
    }

    private static String waypointIconId(String choice) {
        return switch (choice) {
            case "home", "chest", "portal", "danger" -> "minecraft_map:" + choice;
            default -> DEFAULT_ICON;
        };
    }

    private static <T> T enumValue(
            T[] values,
            String serialized,
            java.util.function.Function<T, String> serializer,
            T fallback
    ) {
        for (T value : values) {
            if (serializer.apply(value).equals(serialized)) {
                return value;
            }
        }
        return fallback;
    }

    private static MapUiModel.ActionResult success(String key, Object... arguments) {
        return MapUiModel.ActionResult.success(key, arguments);
    }

    private static MapUiModel.ActionResult disabled(String key, Object... arguments) {
        return MapUiModel.ActionResult.disabled(key, arguments);
    }

    private static MapUiModel.ActionResult error(String key, Object... arguments) {
        return MapUiModel.ActionResult.error(key, arguments);
    }

    private Optional<MapUiModel.ActionResult> writeUnavailable() {
        if (!session.isOpen()) {
            return Optional.of(disabled("screen.minecraft_map.action.disabled.disconnected"));
        }
        SessionSnapshot snapshot = session.snapshot();
        if (recoveryRequired() || snapshot.recoveryPending()) {
            return Optional.of(disabled("screen.minecraft_map.setting.disabled.recovery_required"));
        }
        if (!snapshot.active()) {
            return Optional.of(disabled("screen.minecraft_map.action.disabled.disconnected"));
        }
        return Optional.empty();
    }

    private MapConfig effectiveConfig(MapConfig committed) {
        MapConfig.MinimapSettings queued = queuedMinimapShortcut;
        return queued == null ? committed : committed.withMinimap(queued);
    }

    private static int opacity(double value) {
        return (int) Math.round(Math.max(0.0D, Math.min(1.0D, value)) * 255.0D);
    }

    private static int argb(int rgb) {
        return 0xFF000000 | rgb & 0x00FFFFFF;
    }

    private static double distanceSquared(double x1, double z1, double x2, double z2) {
        double dx = x1 - x2;
        double dz = z1 - z2;
        return dx * dx + dz * dz;
    }

    private static double distanceSquared(
            double x1,
            double y1,
            double z1,
            double x2,
            double y2,
            double z2
    ) {
        double dx = x1 - x2;
        double dy = y1 - y2;
        double dz = z1 - z2;
        return dx * dx + dy * dy + dz * dz;
    }

    private String currentBiomeId() {
        if (client.world == null || client.player == null) {
            return "minecraft:unknown";
        }
        return client.world.getBiome(client.player.getBlockPos()).getKey()
                .map(key -> key.getValue().toString())
                .orElse("minecraft:unknown");
    }

    private ConnectionDisplay connectionDisplay(boolean privacyMode) {
        if (privacyMode) {
            return new ConnectionDisplay(
                    "screen.minecraft_map.value.server_hidden",
                    true,
                    "screen.minecraft_map.value.address_hidden",
                    true
            );
        }
        var server = client.getCurrentServerEntry();
        if (server != null) {
            String name = server.name == null || server.name.isBlank()
                    ? "screen.minecraft_map.value.unknown_server"
                    : server.name;
            boolean addressMissing = server.address == null || server.address.isBlank();
            return new ConnectionDisplay(
                    name,
                    server.name == null || server.name.isBlank(),
                    addressMissing
                            ? "screen.minecraft_map.value.not_connected"
                            : maskServerAddress(server.address),
                    addressMissing
            );
        }
        if (client.isInSingleplayer()) {
            boolean translatedName = client.getServer() == null;
            String name = translatedName
                    ? "screen.minecraft_map.value.singleplayer"
                    : client.getServer().getSaveProperties().getLevelName();
            return new ConnectionDisplay(
                    name,
                    translatedName,
                    "screen.minecraft_map.value.local_world",
                    true
            );
        }
        return new ConnectionDisplay(
                "screen.minecraft_map.value.unknown_server",
                true,
                "screen.minecraft_map.value.not_connected",
                true
        );
    }

    private static String maskServerAddress(String rawAddress) {
        Objects.requireNonNull(rawAddress, "rawAddress");
        String address = rawAddress.strip();
        if (address.isEmpty()) {
            throw new IllegalArgumentException("rawAddress cannot be blank");
        }
        String host = address;
        String port = "";
        if (address.startsWith("[")) {
            int bracket = address.indexOf(']');
            if (bracket > 0) {
                host = address.substring(1, bracket);
                port = address.substring(bracket + 1);
            }
        } else {
            int colon = address.lastIndexOf(':');
            if (colon > 0 && address.indexOf(':') == colon) {
                host = address.substring(0, colon);
                port = address.substring(colon);
            }
        }
        String masked;
        if (host.indexOf(':') >= 0) {
            String[] segments = host.split(":", -1);
            for (int index = 1; index < segments.length - 1; index++) {
                if (!segments[index].isEmpty()) {
                    segments[index] = "***";
                }
            }
            masked = '[' + String.join(":", segments) + ']';
        } else {
            String[] labels = host.split("\\.", -1);
            for (int index = 0; index < labels.length; index++) {
                if (index == labels.length - 1
                        && labels.length > 1
                        && !labels[index].chars().allMatch(Character::isDigit)) {
                    continue;
                }
                labels[index] = maskAddressLabel(labels[index]);
            }
            masked = String.join(".", labels);
        }
        return masked + port;
    }

    private static String maskAddressLabel(String label) {
        if (label.isEmpty()) {
            return "***";
        }
        if (label.length() == 1) {
            return label + "**";
        }
        return label.charAt(0) + "***" + label.charAt(label.length() - 1);
    }

    private static double blocksPerPixel(double zoom) {
        return Math.max(MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL,
                Math.min(MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL, 1.0D / zoom));
    }

    private static double zoomFromBlocksPerPixel(double value) {
        return Math.max(1.0D / MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL,
                Math.min(1.0D / MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL, 1.0D / value));
    }

    private static double layerCenterY(MapLayer layer) {
        return layer.kind() == MapLayer.Kind.CAVE
                ? layer.minimumY() + 7.5D
                : 64.0D;
    }

    private static String viewportKey(String dimension, MapLayer layer) {
        return dimension + '|' + layer.storageName();
    }

    private void requireClientThread() {
        if (!client.isOnThread()) {
            throw new IllegalStateException("Runtime map controller access must use the client thread");
        }
    }

    private record TeleportViewState(String dimensionId, boolean commandAvailable) {
        private TeleportViewState {
            Objects.requireNonNull(dimensionId, "dimensionId");
        }
    }

    private record WaypointViewCacheKey(
            long generation,
            String profileId,
            long waypointRevision,
            boolean fairPlay,
            TeleportViewState teleportState,
            String language,
            Optional<DeathPoint> latestDeath
    ) {
        private WaypointViewCacheKey {
            Objects.requireNonNull(profileId, "profileId");
            Objects.requireNonNull(teleportState, "teleportState");
            Objects.requireNonNull(language, "language");
            Objects.requireNonNull(latestDeath, "latestDeath");
        }
    }

    private record SpatialMarker(
            double x,
            double y,
            double z,
            int argb,
            String iconId,
            boolean deathPoint,
            double distanceSquared
    ) {
        private SpatialMarker {
            Objects.requireNonNull(iconId, "iconId");
        }
    }

    @FunctionalInterface
    private interface WaypointBatchMutation {
        int apply(WaypointService service, Set<UUID> waypointIds);
    }

    @FunctionalInterface
    private interface ProfileActionSupplier {
        MapClientSession.ProfileActionReceipt<ProfileCatalogEntry> start() throws IOException;
    }

    private record PendingProfileAction(
            ProfileUiModel.ActionOperation operation,
            String previousProfileId,
            String failureKey,
            java.util.concurrent.CompletableFuture<MapClientSession.ProfileActionOutcome<ProfileCatalogEntry>> outcome
    ) {
        private PendingProfileAction {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(previousProfileId, "previousProfileId");
            Objects.requireNonNull(failureKey, "failureKey");
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    private record PendingSettingsSave(
            MapUiModel.SettingsSaveOperation operation,
            MapConfig previous,
            MapConfig applied,
            java.util.concurrent.CompletableFuture<MapClientSession.ConfigPersistence> persisted
    ) {
        private PendingSettingsSave {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(applied, "applied");
            Objects.requireNonNull(persisted, "persisted");
        }
    }

    private record PendingWaypointMutation(
            MapUiModel.WaypointMutationOperation operation,
            MapClientSession.WaypointUpdate update,
            MapUiModel.ActionResult committedResult
    ) {
        private PendingWaypointMutation {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(update, "update");
            Objects.requireNonNull(committedResult, "committedResult");
        }
    }

    private record LayerSelectionTarget(
            String dimensionId,
            MapUiModel.LayerSelection selection
    ) {
        private LayerSelectionTarget {
            Objects.requireNonNull(dimensionId, "dimensionId");
            Objects.requireNonNull(selection, "selection");
        }
    }

    private record PendingConfigAction(
            MapUiModel.ConfigActionOperation operation,
            MapConfig previous,
            MapConfig applied,
            Optional<LayerSelectionTarget> layerSelection,
            int attempts,
            int retryStartFailures,
            java.util.concurrent.CompletableFuture<MapClientSession.ConfigPersistence> persisted
    ) {
        private PendingConfigAction {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(applied, "applied");
            layerSelection = Objects.requireNonNull(layerSelection, "layerSelection");
            if (attempts < 1) {
                throw new IllegalArgumentException("attempts must be positive");
            }
            if (retryStartFailures < 0) {
                throw new IllegalArgumentException("retryStartFailures cannot be negative");
            }
            Objects.requireNonNull(persisted, "persisted");
        }
    }

    private record PendingViewportSave(
            MapConfig previous,
            MapConfig applied,
            List<PendingViewport> saving,
            java.util.concurrent.CompletableFuture<MapClientSession.ConfigPersistence> persisted
    ) {
        private PendingViewportSave {
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(applied, "applied");
            saving = List.copyOf(saving);
            Objects.requireNonNull(persisted, "persisted");
        }
    }

    private record PendingMinimapShortcutSave(
            MapConfig previous,
            MapConfig applied,
            MapConfig.MinimapSettings target,
            java.util.concurrent.CompletableFuture<MapClientSession.ConfigPersistence> persisted
    ) {
        private PendingMinimapShortcutSave {
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(applied, "applied");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(persisted, "persisted");
        }
    }

    private record PendingRulesWarningSave(
            MapConfig previous,
            MapConfig applied,
            java.util.concurrent.CompletableFuture<MapClientSession.ConfigPersistence> persisted
    ) {
        private PendingRulesWarningSave {
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(applied, "applied");
            Objects.requireNonNull(persisted, "persisted");
        }
    }

    private record PendingViewport(String dimensionId, MapLayer layer, MapUiModel.Viewport viewport) {
        private PendingViewport {
            Objects.requireNonNull(dimensionId, "dimensionId");
            Objects.requireNonNull(layer, "layer");
            Objects.requireNonNull(viewport, "viewport");
        }
    }

    private record ConnectionDisplay(
            String name,
            boolean nameTranslationKey,
            String address,
            boolean addressTranslationKey
    ) {
        private ConnectionDisplay {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(address, "address");
        }
    }
}
