package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorSnapshot;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.profile.ProfileCatalogEntry;
import com.zoyluo.minecraftmap.radar.RadarPoint;
import com.zoyluo.minecraftmap.waypoint.DeathPoint;
import com.zoyluo.minecraftmap.waypoint.Waypoint;
import com.zoyluo.minecraftmap.waypoint.WaypointGroup;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable, privacy-safe application snapshot. It never exposes a raw server address,
 * server hash hierarchy, player UUID, world, entity, chunk, or absolute path.
 */
public record SessionSnapshot(
        long generation,
        long stateRevision,
        long waypointRevision,
        boolean active,
        Optional<String> profileId,
        Optional<String> selectedManualProfileId,
        List<ProfileCatalogEntry> profiles,
        Optional<String> dimensionId,
        Optional<MapLayer> layer,
        Optional<PlayerPosition> player,
        MapConfig config,
        List<RadarPoint> radar,
        List<Waypoint> waypoints,
        List<WaypointGroup> customWaypointGroups,
        Optional<DeathPoint> latestDeath,
        PipelineMetrics pipeline,
        RepositoryMetrics repository,
        DirtyMetrics dirty,
        int trackedCaveChunks,
        int trackedCaveLayers,
        boolean recoveryPending,
        String latestErrorCode,
        SessionErrorSnapshot errors
) {
    public SessionSnapshot {
        if (stateRevision < 0L || waypointRevision < 0L) {
            throw new IllegalArgumentException("Session revisions cannot be negative");
        }
        profileId = Objects.requireNonNull(profileId, "profileId");
        selectedManualProfileId = Objects.requireNonNull(selectedManualProfileId, "selectedManualProfileId");
        profiles = List.copyOf(profiles);
        dimensionId = Objects.requireNonNull(dimensionId, "dimensionId");
        layer = Objects.requireNonNull(layer, "layer");
        player = Objects.requireNonNull(player, "player");
        config = Objects.requireNonNull(config, "config");
        radar = List.copyOf(radar);
        waypoints = List.copyOf(waypoints);
        customWaypointGroups = List.copyOf(customWaypointGroups);
        latestDeath = Objects.requireNonNull(latestDeath, "latestDeath");
        pipeline = Objects.requireNonNull(pipeline, "pipeline");
        repository = Objects.requireNonNull(repository, "repository");
        dirty = Objects.requireNonNull(dirty, "dirty");
        latestErrorCode = Objects.requireNonNull(latestErrorCode, "latestErrorCode");
        errors = Objects.requireNonNull(errors, "errors");
        if (trackedCaveChunks < 0 || trackedCaveLayers < 0) {
            throw new IllegalArgumentException("Cave usage counts cannot be negative");
        }
        if (active && (profileId.isEmpty() || selectedManualProfileId.isEmpty()
                || dimensionId.isEmpty() || layer.isEmpty() || player.isEmpty())) {
            throw new IllegalArgumentException("Active session snapshots require complete public context");
        }
    }

    public record PlayerPosition(double x, double y, double z, float yaw) {
        public PlayerPosition {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || !Float.isFinite(yaw)) {
                throw new IllegalArgumentException("Player position must be finite");
            }
        }
    }

    public record PipelineMetrics(boolean active, long processedJobs, int queuedJobs, long droppedJobs) {
        public PipelineMetrics {
            if (processedJobs < 0L || queuedJobs < 0 || droppedJobs < 0L) {
                throw new IllegalArgumentException("Pipeline metrics cannot be negative");
            }
        }

        public static PipelineMetrics empty() {
            return new PipelineMetrics(false, 0L, 0, 0L);
        }
    }

    public record RepositoryMetrics(
            int activeTiles,
            long activeBytes,
            long maximumActiveBytes,
            long maximumDiskBytes,
            long completedLoads,
            long completedSaves,
            long recoveries,
            int queuedLoads,
            int inFlightLoads,
            int queuedSaves,
            long droppedLoads,
            long droppedSaves,
            long tileIoFailures
    ) {
        public RepositoryMetrics {
            if (activeTiles < 0 || activeBytes < 0L || maximumActiveBytes < 0L || maximumDiskBytes < 0L
                    || completedLoads < 0L || completedSaves < 0L || recoveries < 0L
                    || queuedLoads < 0 || inFlightLoads < 0 || queuedSaves < 0
                    || droppedLoads < 0L || droppedSaves < 0L || tileIoFailures < 0L) {
                throw new IllegalArgumentException("Repository metrics cannot be negative");
            }
        }

        public static RepositoryMetrics empty(long maximumActiveBytes, long maximumDiskBytes, long tileIoFailures) {
            return new RepositoryMetrics(
                    0, 0L, maximumActiveBytes, maximumDiskBytes,
                    0L, 0L, 0L, 0, 0, 0, 0L, 0L, tileIoFailures
            );
        }
    }

    public record DirtyMetrics(
            int queuedChunks,
            long coalescedSignals,
            long overflowedSignals,
            long capturedSnapshots,
            long unavailableSnapshots
    ) {
        public DirtyMetrics {
            if (queuedChunks < 0 || coalescedSignals < 0L || overflowedSignals < 0L
                    || capturedSnapshots < 0L || unavailableSnapshots < 0L) {
                throw new IllegalArgumentException("Dirty metrics cannot be negative");
            }
        }

        public static DirtyMetrics empty() {
            return new DirtyMetrics(0, 0L, 0L, 0L, 0L);
        }
    }
}
