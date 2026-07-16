package com.zoyluo.minecraftmap.client.ui;

import com.zoyluo.minecraftmap.client.render.MapTileProvider;
import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.zoyluo.minecraftmap.client.ui.MapUiModel.ActionResult;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.SettingsCategory;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.SettingsDraft;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.SettingsSaveResult;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.SettingsSaveStart;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.SettingsView;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.TerrainDetails;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.Viewport;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.WaypointDraft;
import static com.zoyluo.minecraftmap.client.ui.MapUiModel.WorldMapView;

/**
 * Application boundary consumed by client screens.
 *
 * <p>The runtime bridge may delegate to MapConfig, WaypointService, session,
 * diagnostics, and tile services. UI code intentionally has no dependency on
 * those implementations or their persistence models.</p>
 */
public interface MapUiController {
    WorldMapView worldMapView();

    SettingsView settingsView();

    default MapUiModel.CoordinateManagerSessionState coordinateManagerSessionState() {
        return MapUiModel.CoordinateManagerSessionState.defaults();
    }

    default void updateCoordinateManagerSessionState(MapUiModel.CoordinateManagerSessionState state) {
        Objects.requireNonNull(state, "state");
    }

    MapTileProvider tileProvider();

    TerrainDetails terrainAt(String dimensionId, MapLayer layer, int blockX, int blockZ);

    default void viewportChanged(String dimensionId, MapLayer layer, Viewport viewport) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(viewport, "viewport");
    }

    default ActionResult selectDimension(String dimensionId) {
        return unavailable();
    }

    default ActionResult selectLayer(MapUiModel.LayerSelection selection) {
        return startLayerSelection(selection).result();
    }

    /** Starts a durable layer selection; SUCCESS is only reported by its committed completion. */
    default MapUiModel.ConfigActionStart startLayerSelection(MapUiModel.LayerSelection selection) {
        Objects.requireNonNull(selection, "selection");
        return unavailableConfigAction();
    }

    /** Non-consuming result lookup for an operation owner that was temporarily detached. */
    default Optional<MapUiModel.ConfigActionResult> peekConfigActionResult(long operationId) {
        return Optional.empty();
    }

    /** Consumes only the result owned by the supplied operation id. */
    default Optional<MapUiModel.ConfigActionResult> consumeConfigActionResult(long operationId) {
        return Optional.empty();
    }

    default ActionResult createWaypoint(WaypointDraft draft) {
        return startCreateWaypoint(draft).result();
    }

    default MapUiModel.WaypointMutationStart startCreateWaypoint(WaypointDraft draft) {
        Objects.requireNonNull(draft, "draft");
        return unavailableWaypointMutation();
    }

    default ActionResult updateWaypoint(WaypointDraft draft) {
        return startUpdateWaypoint(draft).result();
    }

    default MapUiModel.WaypointMutationStart startUpdateWaypoint(WaypointDraft draft) {
        Objects.requireNonNull(draft, "draft");
        return unavailableWaypointMutation();
    }

    default ActionResult setWaypointsVisible(Set<UUID> waypointIds, boolean visible) {
        return startSetWaypointsVisible(waypointIds, visible).result();
    }

    default MapUiModel.WaypointMutationStart startSetWaypointsVisible(
            Set<UUID> waypointIds,
            boolean visible
    ) {
        Objects.requireNonNull(waypointIds, "waypointIds");
        return unavailableWaypointMutation();
    }

    default ActionResult setWaypointsGroup(Set<UUID> waypointIds, String groupId) {
        return startSetWaypointsGroup(waypointIds, groupId).result();
    }

    default MapUiModel.WaypointMutationStart startSetWaypointsGroup(
            Set<UUID> waypointIds,
            String groupId
    ) {
        Objects.requireNonNull(waypointIds, "waypointIds");
        Objects.requireNonNull(groupId, "groupId");
        return unavailableWaypointMutation();
    }

    default ActionResult setWaypointsColor(Set<UUID> waypointIds, int colorArgb) {
        return startSetWaypointsColor(waypointIds, colorArgb).result();
    }

    default MapUiModel.WaypointMutationStart startSetWaypointsColor(
            Set<UUID> waypointIds,
            int colorArgb
    ) {
        Objects.requireNonNull(waypointIds, "waypointIds");
        return unavailableWaypointMutation();
    }

    default ActionResult setWaypointsFavorite(Set<UUID> waypointIds, boolean favorite) {
        return startSetWaypointsFavorite(waypointIds, favorite).result();
    }

    default MapUiModel.WaypointMutationStart startSetWaypointsFavorite(
            Set<UUID> waypointIds,
            boolean favorite
    ) {
        Objects.requireNonNull(waypointIds, "waypointIds");
        return unavailableWaypointMutation();
    }

    /** Removes a logical custom group by moving all of its points back to General. */
    default ActionResult deleteWaypointGroup(String groupId) {
        return startDeleteWaypointGroup(groupId).result();
    }

    default MapUiModel.WaypointMutationStart startDeleteWaypointGroup(String groupId) {
        Objects.requireNonNull(groupId, "groupId");
        return unavailableWaypointMutation();
    }

    default ActionResult renameWaypointGroup(String groupId, String displayName) {
        return startRenameWaypointGroup(groupId, displayName).result();
    }

    default MapUiModel.WaypointMutationStart startRenameWaypointGroup(
            String groupId,
            String displayName
    ) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(displayName, "displayName");
        return unavailableWaypointMutation();
    }

    default Optional<UUID> findDuplicateWaypoint(
            String dimensionId,
            double x,
            double y,
            double z,
            Optional<UUID> excludedWaypointId
    ) {
        return Optional.empty();
    }

    default ActionResult deleteWaypoints(Set<UUID> waypointIds, boolean includeDeathPoint) {
        return startDeleteWaypoints(waypointIds, includeDeathPoint).result();
    }

    default MapUiModel.WaypointMutationStart startDeleteWaypoints(
            Set<UUID> waypointIds,
            boolean includeDeathPoint
    ) {
        Objects.requireNonNull(waypointIds, "waypointIds");
        return unavailableWaypointMutation();
    }

    default ActionResult undoLastWaypointDelete() {
        return startUndoLastWaypointDelete().result();
    }

    default MapUiModel.WaypointMutationStart startUndoLastWaypointDelete() {
        return unavailableWaypointMutation();
    }

    /** Non-consuming result lookup scoped to the supplied operation owner. */
    default Optional<MapUiModel.WaypointMutationResult> peekWaypointMutationResult(long operationId) {
        return Optional.empty();
    }

    /** Consumes exactly one completed result owned by the supplied operation ID. */
    default Optional<MapUiModel.WaypointMutationResult> consumeWaypointMutationResult(long operationId) {
        return Optional.empty();
    }

    /** Clears the one-step delete undo when its owning waypoint panel closes. */
    default void waypointPanelClosed() {
    }

    default ActionResult teleportToWaypoint(UUID waypointId) {
        return unavailable();
    }

    default ActionResult teleportToCoordinates(String dimensionId, double x, double y, double z) {
        return unavailable();
    }

    /** Empty when a one-shot coordinate teleport is currently safe and available. */
    default Optional<String> coordinateTeleportDisabledReason(
            String dimensionId,
            double x,
            double y,
            double z
    ) {
        return Optional.of("screen.minecraft_map.teleport.disabled.disconnected");
    }

    /** Applies a non-persistent live preview; committed state must remain unchanged. */
    default ActionResult previewSettings(SettingsDraft draft) {
        return unavailable();
    }

    default SettingsSaveStart applySettings(SettingsDraft draft) {
        return new SettingsSaveStart(Optional.empty(), unavailable());
    }

    /** Non-consuming view of a completed asynchronous Apply, used to safely recover screen ownership. */
    default Optional<SettingsSaveResult> peekSettingsSaveResult() {
        return Optional.empty();
    }

    /** Consumes a completed Apply only when it belongs to the supplied operation id. */
    default Optional<SettingsSaveResult> consumeSettingsSaveResult(long operationId) {
        return Optional.empty();
    }

    default void discardSettingsPreview() {
    }

    default SettingsDraft resetCategory(SettingsDraft current, SettingsCategory category) {
        return Objects.requireNonNull(current, "current");
    }

    default SettingsDraft resetAllSettings(SettingsDraft current) {
        return Objects.requireNonNull(current, "current");
    }

    /** Handles settings actions such as opening Minecraft's native language screen. */
    default ActionResult activateSetting(String settingId) {
        return unavailable();
    }

    /** Opens the destructive-rebuild confirmation when both JSON copies are unreadable. */
    default ActionResult requestDataRecovery() {
        return unavailable();
    }

    default boolean recoveryRequired() {
        return false;
    }

    private static ActionResult unavailable() {
        return ActionResult.disabled("screen.minecraft_map.action.bridge_unavailable");
    }

    private static MapUiModel.ConfigActionStart unavailableConfigAction() {
        return new MapUiModel.ConfigActionStart(Optional.empty(), unavailable());
    }

    private static MapUiModel.WaypointMutationStart unavailableWaypointMutation() {
        return new MapUiModel.WaypointMutationStart(Optional.empty(), unavailable());
    }
}
