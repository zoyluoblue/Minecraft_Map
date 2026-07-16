package com.zoyluo.minecraftmap.verification;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.config.PerformancePreset;
import com.zoyluo.minecraftmap.client.runtime.OpenPreparationGateVerification;
import com.zoyluo.minecraftmap.client.runtime.RuntimeStatusVerification;
import com.zoyluo.minecraftmap.client.runtime.WaypointOperationOwnershipVerification;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.session.AutomaticCaveDetectorVerification;
import com.zoyluo.minecraftmap.session.CaveLayerImpactVerification;
import com.zoyluo.minecraftmap.session.CaveLayerUsage;
import com.zoyluo.minecraftmap.session.DeathEdgeTracker;
import com.zoyluo.minecraftmap.session.MapLayerPolicy;
import com.zoyluo.minecraftmap.session.LoadedChunkSweepVerification;
import com.zoyluo.minecraftmap.session.SessionLifecycle;
import com.zoyluo.minecraftmap.session.SessionWorkBudget;
import com.zoyluo.minecraftmap.session.WaypointPersistenceVerification;

import java.util.Map;
import java.util.OptionalInt;

public final class SessionLogicVerificationMain {
    private SessionLogicVerificationMain() {
    }

    public static void main(String[] arguments) {
        verifyLifecycleInvalidation();
        verifyPresetBudgets();
        verifyDeathEdge();
        verifyLayerPolicy();
        verifyCaveLayerBoundAndPin();
        int automaticCaveChecks = AutomaticCaveDetectorVerification.verify();
        int caveLayerImpactChecks = CaveLayerImpactVerification.verify();
        int sweepChecks = LoadedChunkSweepVerification.verify();
        int openPreparationChecks = OpenPreparationGateVerification.verify();
        int waypointPersistenceChecks = WaypointPersistenceVerification.verify();
        int waypointOperationChecks = WaypointOperationOwnershipVerification.verify();
        System.out.println("Minecraft Map session logic verification: PASS (5 scenarios, "
                + automaticCaveChecks + " automatic-cave checks, "
                + caveLayerImpactChecks + " cave-layer impact checks, "
                + sweepChecks + " loaded-chunk sweep checks, "
                + openPreparationChecks + " async-open gate checks, "
                + waypointPersistenceChecks + " waypoint-persistence checks, "
                + waypointOperationChecks + " waypoint-operation ownership checks)");
    }

    private static void verifyLifecycleInvalidation() {
        RuntimeStatusVerification.verify();
        SessionLifecycle lifecycle = new SessionLifecycle();
        expect(lifecycle.state() == SessionLifecycle.State.CLOSED, "lifecycle starts closed");
        long first = lifecycle.open();
        expect(first > 0L && lifecycle.matches(first), "open generation is active");
        long prepared = lifecycle.nextOpenContextGeneration();
        expect(!lifecycle.commitOpenContextGeneration(first + 1L, prepared)
                        && lifecycle.matches(first),
                "stale prepared generation cannot invalidate the current runtime");
        expect(lifecycle.commitOpenContextGeneration(first, prepared) && lifecycle.matches(prepared),
                "matching prepared generation publishes atomically");
        long dimension = lifecycle.invalidateOpenContext();
        expect(dimension > first && !lifecycle.matches(first) && lifecycle.matches(dimension),
                "dimension change invalidates prior generation");
        long closed = lifecycle.close();
        expect(closed > dimension && !lifecycle.matches(dimension), "close invalidates all open work");
    }

    private static void verifyPresetBudgets() {
        SessionWorkBudget power = SessionWorkBudget.forPreset(PerformancePreset.POWER_SAVING);
        SessionWorkBudget balanced = SessionWorkBudget.forPreset(PerformancePreset.BALANCED);
        SessionWorkBudget high = SessionWorkBudget.forPreset(PerformancePreset.HIGH_RESPONSE);
        expect(power.chunkSnapshotsPerTick() < balanced.chunkSnapshotsPerTick(), "balanced exceeds power budget");
        expect(balanced.chunkSnapshotsPerTick() < high.chunkSnapshotsPerTick(), "high exceeds balanced budget");
        expect(power.refreshRadarOn(4L) && !power.refreshRadarOn(3L), "power radar cadence is fixed");
        expect(high.refreshRadarOn(17L), "high response refreshes every tick");
        expect(balanced.chunkSnapshotsOn(7L, true) == 2,
                "visible presentation retains the preset chunk budget");
        expect(balanced.chunkSnapshotsOn(20L, false) == 1
                        && balanced.chunkSnapshotsOn(19L, false) == 0,
                "hidden presentation performs one bounded chunk refresh per second");
        expect(balanced.refreshRadarOn(40L, false) && !balanced.refreshRadarOn(39L, false),
                "hidden presentation refreshes radar once per second");
    }

    private static void verifyDeathEdge() {
        DeathEdgeTracker tracker = new DeathEdgeTracker();
        tracker.reset(false);
        expect(!tracker.update(false), "alive does not create a death");
        expect(tracker.update(true), "alive-to-dead creates one death");
        expect(!tracker.update(true), "remaining dead does not duplicate death");
        expect(!tracker.update(false), "respawn only rearms the edge");
        expect(tracker.update(true), "later death creates a new edge");
        tracker.reset(true);
        expect(!tracker.update(true), "opening while already dead does not create a false death");
    }

    private static void verifyLayerPolicy() {
        MapConfig defaults = MapConfig.defaults();
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.OVERWORLD, 70, defaults, false)
                        .equals(MapLayer.surface()),
                "open-sky Overworld presentation uses surface");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.OVERWORLD, 70, defaults, true)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, 4)),
                "covered Overworld presentation follows the block below the player");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.OVERWORLD, 16, manualCaveConfig(), false)
                        .equals(MapLayer.surface()),
                "legacy manual cave fields cannot force live cave presentation");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.OVERWORLD, 16, manualCaveConfig(), true)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, 0)),
                "automatic cave layer uses player Y minus one at a band boundary");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.END, 70, manualCaveConfig(), true)
                        .equals(MapLayer.surface()),
                "End never creates a cave slice");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.NETHER, -16, defaults, false)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, -2)),
                "Nether follows player Y minus one across a negative boundary");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.NETHER, 16, defaults, false)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, 0)),
                "Nether follows player Y minus one across a positive boundary");
        MapConfig overworldFollow = withDimensionMode(
                defaults,
                MapLayerPolicy.OVERWORLD,
                MapConfig.DimensionLayerMode.FOLLOW_PLAYER,
                -6
        );
        expect(MapLayerPolicy.selectSavedView(MapLayerPolicy.OVERWORLD, 70, overworldFollow)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, -6)),
                "persisted follow metadata remains readable for schema compatibility");
        MapConfig overworldLocked = withDimensionMode(
                defaults,
                MapLayerPolicy.OVERWORLD,
                MapConfig.DimensionLayerMode.LOCKED_SLICE,
                -6
        );
        expect(MapLayerPolicy.persistedMode(MapLayerPolicy.OVERWORLD, overworldLocked)
                        == MapConfig.DimensionLayerMode.LOCKED_SLICE,
                "legacy locked metadata remains readable without controlling the live layer");
        MapConfig overworldSurface = withDimensionMode(
                manualCaveConfig(),
                MapLayerPolicy.OVERWORLD,
                MapConfig.DimensionLayerMode.SURFACE,
                -6
        );
        expect(MapLayerPolicy.persistedMode(MapLayerPolicy.OVERWORLD, overworldSurface)
                        == MapConfig.DimensionLayerMode.SURFACE,
                "saved Overworld surface metadata remains readable");
        MapConfig netherLocked = withDimensionMode(
                defaults,
                MapLayerPolicy.NETHER,
                MapConfig.DimensionLayerMode.LOCKED_SLICE,
                3
        );
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.NETHER, -17, netherLocked, false)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, -2)),
                "legacy Nether lock cannot override live height following");
        MapConfig netherFollow = withDimensionMode(
                manualCaveConfig(),
                MapLayerPolicy.NETHER,
                MapConfig.DimensionLayerMode.FOLLOW_PLAYER,
                3
        );
        expect(MapLayerPolicy.selectSavedView(MapLayerPolicy.NETHER, -17, netherFollow)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, 3)),
                "off-dimension Nether follow view restores its last observed band");
        expect(MapLayerPolicy.selectLive(MapLayerPolicy.NETHER, 70, defaults.withFairPlayMode(true), true)
                        .equals(MapLayer.surface()),
                "Fair Play forces surface without deleting cached layers");
        expect(MapLayerPolicy.persistedMode(MapLayerPolicy.NETHER, netherLocked.withFairPlayMode(true))
                        == MapConfig.DimensionLayerMode.LOCKED_SLICE
                        && MapLayerPolicy.selectLive(MapLayerPolicy.NETHER, -17, netherLocked, false)
                        .equals(new MapLayer(MapLayer.Kind.CAVE, -2)),
                "Fair Play presentation does not erase legacy metadata or change automatic follow");
        expect(MapLayerPolicy.selectLive("example:custom", 16, defaults, true).equals(MapLayer.surface()),
                "unknown dimensions remain surface-only");
    }

    private static void verifyCaveLayerBoundAndPin() {
        CaveLayerUsage usage = new CaveLayerUsage();
        for (int index = -4; index < 4; index++) {
            usage.touch(new MapLayer(MapLayer.Kind.CAVE, index), new MapLayer(MapLayer.Kind.CAVE, -4));
        }
        expect(usage.size() == MapConstants.MAX_CAVE_LAYERS_PER_CHUNK, "cave layer usage reaches hard bound");
        OptionalInt evicted = usage.touch(
                new MapLayer(MapLayer.Kind.CAVE, 4),
                new MapLayer(MapLayer.Kind.CAVE, -4)
        );
        expect(evicted.isPresent() && evicted.getAsInt() == -3, "oldest non-current layer is evicted");
        expect(usage.contains(-4), "current negative layer remains pinned");
        expect(usage.contains(4) && usage.size() == MapConstants.MAX_CAVE_LAYERS_PER_CHUNK,
                "new layer enters without exceeding the hard bound");
        usage.touch(MapLayer.surface(), MapLayer.surface());
        expect(usage.size() == MapConstants.MAX_CAVE_LAYERS_PER_CHUNK, "surface view does not consume cave slots");
    }

    private static MapConfig manualCaveConfig() {
        MapConfig defaults = MapConfig.defaults();
        return new MapConfig(
                defaults.minimap(),
                new MapConfig.WorldMapSettings(1.0, true, false, -3, Map.of()),
                defaults.radar(),
                defaults.waypoints(),
                defaults.renderingMode(),
                defaults.performance(),
                false,
                defaults.privacyMode(),
                defaults.reducedMotion(),
                defaults.serverRulesWarningShown()
        );
    }

    private static MapConfig withDimensionMode(
            MapConfig base,
            String dimensionId,
            MapConfig.DimensionLayerMode mode,
            int lockedLayer
    ) {
        MapConfig.WorldMapSettings world = base.worldMap();
        return new MapConfig(
                base.minimap(),
                new MapConfig.WorldMapSettings(
                        world.defaultZoom(),
                        world.caveModeManuallyEnabled(),
                        world.sliceFollowsPlayer(),
                        world.lockedSliceLayer(),
                        Map.of(
                                dimensionId,
                                new MapConfig.DimensionView(0.0, 0.0, 1.0, lockedLayer, mode)
                        )
                ),
                base.radar(),
                base.waypoints(),
                base.renderingMode(),
                base.performance(),
                base.fairPlayMode(),
                base.privacyMode(),
                base.reducedMotion(),
                base.serverRulesWarningShown()
        );
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed scenario: " + scenario);
        }
    }
}
