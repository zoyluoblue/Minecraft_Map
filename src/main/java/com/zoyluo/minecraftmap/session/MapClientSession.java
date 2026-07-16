package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.capture.ChunkMapSnapshot;
import com.zoyluo.minecraftmap.capture.ClientChunkSnapshotter;
import com.zoyluo.minecraftmap.capture.DirtyChunkQueue;
import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.config.MapConfigStore;
import com.zoyluo.minecraftmap.config.ConfigScopes;
import com.zoyluo.minecraftmap.config.ScopedConfigTransactionStore;
import com.zoyluo.minecraftmap.diagnostics.SessionDiagnostics;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorCode;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorSnapshot;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.persistence.TileCodec;
import com.zoyluo.minecraftmap.persistence.TileStore;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;
import com.zoyluo.minecraftmap.pipeline.MapPipeline;
import com.zoyluo.minecraftmap.pipeline.MapTileRepository;
import com.zoyluo.minecraftmap.profile.InstallationSalt;
import com.zoyluo.minecraftmap.profile.InstallationSaltStore;
import com.zoyluo.minecraftmap.profile.PlayerScopeIdentity;
import com.zoyluo.minecraftmap.profile.ProfileCatalog;
import com.zoyluo.minecraftmap.profile.ProfileCatalogEntry;
import com.zoyluo.minecraftmap.profile.ProfileCatalogService;
import com.zoyluo.minecraftmap.profile.ProfileCatalogStore;
import com.zoyluo.minecraftmap.profile.ProfileIdentity;
import com.zoyluo.minecraftmap.profile.ProfilePaths;
import com.zoyluo.minecraftmap.radar.RadarPoint;
import com.zoyluo.minecraftmap.radar.RadarTracker;
import com.zoyluo.minecraftmap.waypoint.DeathPoint;
import com.zoyluo.minecraftmap.waypoint.WaypointData;
import com.zoyluo.minecraftmap.waypoint.WaypointService;
import com.zoyluo.minecraftmap.waypoint.WaypointStore;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.WorldChunk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Client-only application service that owns one active map profile and dimension runtime.
 * All methods touching Minecraft state must run on the client thread. Background workers
 * receive immutable snapshots and stable identifiers only.
 */
public final class MapClientSession implements AutoCloseable {
    private static final int DIRTY_CHUNK_CAPACITY = 1_024;
    private static final int MAX_TRACKED_CAVE_CHUNKS = 4_096;

    private final MinecraftClient client;
    private final Path dataRoot;
    private final ProfilePaths profilePaths;
    private final InstallationSaltStore saltStore;
    private final Path globalConfigDirectory;
    private final ProfileStoreWriteCoordinator profileStoreWrites = new ProfileStoreWriteCoordinator();
    private final SessionLifecycle lifecycle = new SessionLifecycle();
    private final SessionDiagnostics diagnostics = new SessionDiagnostics();
    private final RadarTracker radarTracker = new RadarTracker();
    private final DeathEdgeTracker deathEdges = new DeathEdgeTracker();
    private final Clock clock;
    private final ExecutorService preparationExecutor;

    private volatile ScopeState scope;
    private volatile ProfileState profile;
    private volatile DimensionRuntime runtime;
    private DirtyChunkQueue dirtyChunks = new DirtyChunkQueue(DIRTY_CHUNK_CAPACITY);
    private LoadedChunkSweep loadedChunkSweep;
    private List<RadarPoint> radarSnapshot = List.of();
    private long tick;
    private long capturedSnapshots;
    private long unavailableSnapshots;
    private long stateRevision;
    private long waypointRevision;
    private MapConfig globalConfig = MapConfig.defaults();
    private MapConfigStore globalConfigStore;
    private boolean globalConfigInitialized;
    private boolean globalConfigRepairPending;
    private volatile CompletableFuture<Void> pendingDrain = CompletableFuture.completedFuture(null);
    private boolean presentationActive = true;
    private long nextProfileActionId;
    private ActiveProfileAction activeProfileAction;

    public enum ConfigPersistence {
        COMMITTED,
        JOURNALED_PENDING,
        NOT_RECORDED
    }

    public record ConfigUpdate(MapConfig config, CompletableFuture<ConfigPersistence> persisted) {
        public ConfigUpdate {
            Objects.requireNonNull(config, "config");
            Objects.requireNonNull(persisted, "persisted");
        }
    }

    public enum WaypointPersistence {
        COMMITTED,
        NOT_RECORDED
    }

    public static final class WaypointUpdate {
        private final ProfileState owner;
        private final WaypointService previousAuthority;
        private final WaypointService appliedAuthority;
        private final WaypointData previous;
        private final WaypointData applied;
        private final CompletableFuture<WaypointPersistence> persisted;

        private WaypointUpdate(
                ProfileState owner,
                WaypointService previousAuthority,
                WaypointService appliedAuthority,
                WaypointData previous,
                WaypointData applied,
                CompletableFuture<WaypointPersistence> persisted
        ) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.previousAuthority = Objects.requireNonNull(previousAuthority, "previousAuthority");
            this.appliedAuthority = Objects.requireNonNull(appliedAuthority, "appliedAuthority");
            this.previous = Objects.requireNonNull(previous, "previous");
            this.applied = Objects.requireNonNull(applied, "applied");
            this.persisted = Objects.requireNonNull(persisted, "persisted");
        }

        public WaypointData previous() {
            return previous;
        }

        public WaypointData applied() {
            return applied;
        }

        public CompletableFuture<WaypointPersistence> persisted() {
            return persisted;
        }

        /** Current panel-scoped undo state on the exact authority restored after a failed write. */
        public boolean previousUndoAvailable() {
            return previousAuthority.hasUndo();
        }

        /** Current panel-scoped undo state on the optimistic authority retained after commit. */
        public boolean appliedUndoAvailable() {
            return appliedAuthority.hasUndo();
        }

        /** A panel close invalidates undo on both possible post-write authorities. */
        public void clearPanelUndo() {
            previousAuthority.closePanel();
            if (appliedAuthority != previousAuthority) {
                appliedAuthority.closePanel();
            }
        }
    }

    public enum ProfileActionKind {
        CREATE,
        SWITCH,
        RENAME,
        ARCHIVE,
        UNARCHIVE
    }

    public enum ProfileActionStatus {
        COMMITTED,
        REJECTED,
        FAILED,
        STALE
    }

    /** Typed completion; callers never need to infer action state from a localized message key. */
    public record ProfileActionOutcome<T>(
            ProfileActionStatus status,
            Optional<T> value,
            Optional<Throwable> failure
    ) {
        public ProfileActionOutcome {
            Objects.requireNonNull(status, "status");
            value = Objects.requireNonNull(value, "value");
            failure = Objects.requireNonNull(failure, "failure");
            if (status == ProfileActionStatus.COMMITTED && value.isEmpty()) {
                throw new IllegalArgumentException("A committed profile action requires a value");
            }
            if (status == ProfileActionStatus.FAILED && failure.isEmpty()) {
                throw new IllegalArgumentException("A failed profile action requires a cause");
            }
        }

        private static <T> ProfileActionOutcome<T> committed(T value) {
            return new ProfileActionOutcome<>(
                    ProfileActionStatus.COMMITTED,
                    Optional.of(Objects.requireNonNull(value, "value")),
                    Optional.empty()
            );
        }

        private static <T> ProfileActionOutcome<T> rejected() {
            return new ProfileActionOutcome<>(ProfileActionStatus.REJECTED, Optional.empty(), Optional.empty());
        }

        private static <T> ProfileActionOutcome<T> failed(Throwable failure) {
            return new ProfileActionOutcome<>(
                    ProfileActionStatus.FAILED,
                    Optional.empty(),
                    Optional.of(Objects.requireNonNull(failure, "failure"))
            );
        }

        private static <T> ProfileActionOutcome<T> stale() {
            return new ProfileActionOutcome<>(ProfileActionStatus.STALE, Optional.empty(), Optional.empty());
        }
    }

    public record ProfileActionReceipt<T>(
            long operationId,
            ProfileActionKind kind,
            boolean accepted,
            CompletableFuture<ProfileActionOutcome<T>> outcome
    ) {
        public ProfileActionReceipt {
            if (operationId <= 0L) {
                throw new IllegalArgumentException("operationId must be positive");
            }
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    public MapClientSession(MinecraftClient client, Path dataRoot) {
        this(client, dataRoot, Clock.systemUTC());
    }

    MapClientSession(MinecraftClient client, Path dataRoot, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.dataRoot = Objects.requireNonNull(dataRoot, "dataRoot").toAbsolutePath().normalize();
        this.profilePaths = new ProfilePaths(this.dataRoot);
        this.saltStore = new InstallationSaltStore(this.dataRoot);
        this.globalConfigDirectory = this.dataRoot.resolve("global");
        this.globalConfigStore = new MapConfigStore(globalConfigDirectory);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.preparationExecutor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(2),
                task -> {
                    Thread thread = new Thread(task, "minecraft-map-profile-prepare");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /**
     * Performs every open-time filesystem read, recovery replay, and initial catalog write on the
     * single preparation worker. The returned value owns no Minecraft objects or live workers.
     */
    public CompletableFuture<PreparedOpen> prepareOpen(
            String serverIdentity,
            UUID playerUuid,
            String manualProfileId
    ) {
        requireClientThread();
        Objects.requireNonNull(serverIdentity, "serverIdentity");
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (!isReadyToOpen() || lifecycle.state() != SessionLifecycle.State.CLOSED) {
            return CompletableFuture.failedFuture(
                    new IOException("MMAP-SESSION-DRAIN-PENDING: accepted writes are still draining")
            );
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return prepareOpenBlocking(serverIdentity, playerUuid, manualProfileId);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, preparationExecutor);
    }

    private PreparedOpen prepareOpenBlocking(
            String serverIdentity,
            UUID playerUuid,
            String manualProfileId
    ) throws IOException {
        InstallationSalt salt = saltStore.loadOrCreate();
        MapConfigStore openedGlobalConfigStore = new MapConfigStore(globalConfigDirectory);
        boolean openedGlobalConfigInitialized = storeExists(openedGlobalConfigStore);
        MapConfigStore.LoadResult globalLoad = openedGlobalConfigStore.load();
        ConfigPreparationState configState = new ConfigPreparationState(
                openedGlobalConfigStore,
                globalLoad.config(),
                openedGlobalConfigInitialized,
                globalLoad.repairPending()
        );

        PlayerScopeIdentity playerScope = ProfileIdentity.derivePlayerScope(salt, serverIdentity, playerUuid);
        Path playerDirectory = profilePaths.playerDirectory(playerScope);
        ProfileCatalogStore catalogStore = new ProfileCatalogStore(playerDirectory);
        ProfileCatalogStore.LoadResult catalogLoad = catalogStore.loadOrCreate();
        ProfileCatalogService catalog = new ProfileCatalogService(catalogLoad.catalog());
        MapConfigStore serverConfigStore = new MapConfigStore(profilePaths.serverConfigDirectory(playerScope));
        boolean serverConfigInitialized = storeExists(serverConfigStore);
        MapConfigStore.LoadResult serverConfigLoad = serverConfigStore.load();
        ScopeState openedScope = new ScopeState(
                salt,
                playerScope,
                catalogStore,
                catalog,
                catalogLoad.repairPending(),
                serverConfigStore,
                serverConfigLoad.config(),
                serverConfigInitialized,
                serverConfigLoad.repairPending()
        );
        if (manualProfileId != null) {
            if (catalogLoad.repairPending()) {
                throw new IOException(
                        "MMAP-PROFILE-RECOVERY-PENDING: verified backup is read-only until repair succeeds"
                );
            }
            catalog.switchTo(manualProfileId);
            ProfileCatalog selected = catalog.snapshot();
            catalogStore.save(selected);
            openedScope.catalogSnapshot = selected;
        }
        PreparedProfile prepared = loadProfile(
                configState,
                openedScope,
                catalog.selectedProfile().manualProfileId()
        );
        return new PreparedOpen(configState, openedScope, prepared);
    }

    /** Commits a prepared open on the client thread and creates all Minecraft-facing resources. */
    public void commitOpen(PreparedOpen preparedOpen) throws IOException {
        requireClientThread();
        Objects.requireNonNull(preparedOpen, "preparedOpen").claim();
        ClientWorld world = requireWorld();
        ClientPlayerEntity player = requirePlayer();
        if (!isReadyToOpen() || lifecycle.state() != SessionLifecycle.State.CLOSED
                || scope != null || profile != null || runtime != null) {
            throw new IOException("MMAP-SESSION-OPEN-STALE: session state changed during preparation");
        }

        ProfileState openedProfile = null;
        DimensionRuntime openedRuntime = null;
        boolean lifecycleOpened = false;
        try {
            openedProfile = preparedOpen.profile.startWriter(
                    client,
                    preparedOpen.scope.catalogStore,
                    profileStoreWrites,
                    diagnostics
            );
            long generation = lifecycle.open();
            lifecycleOpened = true;
            String dimensionId = dimensionId(world);
            MapLayer layer = MapLayerPolicy.selectLive(
                    dimensionId,
                    player.getBlockY(),
                    openedProfile.config,
                    false
            );
            openedRuntime = createRuntime(generation, openedProfile, dimensionId, layer);

            globalConfigStore = preparedOpen.configState.globalConfigStore;
            globalConfig = ConfigScopes.globalProjection(openedProfile.config);
            globalConfigInitialized = true;
            globalConfigRepairPending = preparedOpen.configState.globalConfigRepairPending;
            preparedOpen.scope.serverConfig = ConfigScopes.serverProjection(openedProfile.config);
            preparedOpen.scope.serverConfigInitialized = true;
            scope = preparedOpen.scope;
            profile = openedProfile;
            runtime = openedRuntime;
            queueConfigNormalization(openedProfile, preparedOpen.profile.configScopeNormalizationNeeded);
            advanceStateRevision(false);
            resetVolatileState(player.isDead());
        } catch (RuntimeException failure) {
            diagnostics.record(SessionErrorCode.SESSION_OPEN_FAILED);
            runtime = null;
            profile = null;
            scope = null;
            if (openedRuntime != null) {
                openedRuntime.close();
            }
            if (openedProfile != null) {
                appendDrain(openedProfile.closeAndDrain());
            }
            if (lifecycleOpened) {
                lifecycle.close();
            }
            throw failure;
        }
    }

    public boolean isOpen() {
        return lifecycle.state() == SessionLifecycle.State.OPEN && profile != null && runtime != null;
    }

    /** New stores must not open until every accepted write from the previous store lifetime settles. */
    public boolean isReadyToOpen() {
        return pendingDrain.isDone();
    }

    /** Bounded process-shutdown barrier; it never performs filesystem work on the caller thread. */
    public boolean awaitPendingWrites(long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(unit, "unit");
        if (timeout < 0L) {
            throw new IllegalArgumentException("timeout cannot be negative");
        }
        try {
            pendingDrain.get(timeout, unit);
            return true;
        } catch (TimeoutException timeoutFailure) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_SHUTDOWN_TIMEOUT);
            return false;
        } catch (ExecutionException failed) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
            return false;
        }
    }

    public long generation() {
        return lifecycle.generation();
    }

    /** Controls bounded background cadence when neither minimap nor a map-owned screen is visible. */
    public void setPresentationActive(boolean active) {
        requireClientThread();
        presentationActive = active;
    }

    public MapConfig config() {
        ProfileState current = requireProfileState();
        return current.config;
    }

    public WaypointData waypoints() {
        return requireProfileState().waypointSnapshot;
    }

    /** True while a foreground or automatic waypoint write still owns commit/rollback authority. */
    public boolean waypointMutationPending() {
        requireClientThread();
        ProfileState current = profile;
        return current != null && current.waypointMutations.pending();
    }

    public ProfileCatalog profileCatalog() {
        ScopeState current = requireScopeState();
        return current.catalogSnapshot;
    }

    public MapConfig updateConfig(UnaryOperator<MapConfig> mutation) {
        return updateConfigWithReceipt(mutation).config();
    }

    public ConfigUpdate updateConfigWithReceipt(UnaryOperator<MapConfig> mutation) {
        requireClientThread();
        Objects.requireNonNull(mutation, "mutation");
        ProfileState current = requireProfileState();
        if (current.configRepairPending) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
            throw new IllegalStateException("Config recovery repair is pending");
        }
        if (!current.mutationGate.tryBeginConfig(current.writer.configIdle())) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
            throw new IllegalStateException("A config transaction or profile action is already in flight");
        }
        MapConfig previous = current.config;
        MapConfig updated;
        CoalescingProfileWriter.ConfigSaveReceipt save;
        try {
            updated = Objects.requireNonNull(mutation.apply(previous), "updatedConfig");
            applyRuntimeConfig(current, previous, updated);
            save = current.writer.saveConfigWithReceipt(updated);
        } catch (RuntimeException failure) {
            current.mutationGate.completeConfig(CoalescingProfileWriter.ConfigPersistence.NOT_RECORDED);
            throw failure;
        }
        observeConfigReceipt(current, save);
        CompletableFuture<ConfigPersistence> persisted = save.completion().thenApply(status -> switch (status) {
            case COMMITTED -> ConfigPersistence.COMMITTED;
            case JOURNALED_PENDING -> ConfigPersistence.JOURNALED_PENDING;
            case NOT_RECORDED -> ConfigPersistence.NOT_RECORDED;
        });
        return new ConfigUpdate(updated, persisted);
    }

    /** Restores live state only when a failed Apply never created durable intent. */
    public boolean restoreConfigAfterFailedPersistence(MapConfig expected, MapConfig previous) {
        requireClientThread();
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(previous, "previous");
        ProfileState current = requireProfileState();
        if (!current.config.equals(expected) || !current.writer.configIdle()) {
            return false;
        }
        applyRuntimeConfig(current, expected, previous);
        return true;
    }

    private void applyRuntimeConfig(ProfileState current, MapConfig previous, MapConfig updated) {
        current.config = updated;
        advanceStateRevision(false);
        globalConfig = ConfigScopes.globalProjection(updated);
        globalConfigInitialized = true;
        ScopeState currentScope = scope;
        if (currentScope != null) {
            currentScope.serverConfig = ConfigScopes.serverProjection(updated);
            currentScope.serverConfigInitialized = true;
        }
        if (previous.activeCacheBytes() != updated.activeCacheBytes()
                || previous.diskCacheBytes() != updated.diskCacheBytes()) {
            current.repository.reconfigure(updated.activeCacheBytes(), updated.diskCacheBytes());
        }
        if (previous.renderingMode() != updated.renderingMode()) {
            rebuildCurrentRuntime();
        } else {
            if (!updated.entityRadarEnabled() || updated.fairPlayMode()) {
                radarSnapshot = List.of();
            }
            refreshLayerFromPlayer();
        }
    }

    public WaypointData mutateWaypoints(Consumer<WaypointService> mutation) {
        return mutateWaypointsWithReceipt(mutation).applied();
    }

    public WaypointUpdate mutateWaypointsWithReceipt(Consumer<WaypointService> mutation) {
        requireClientThread();
        Objects.requireNonNull(mutation, "mutation");
        ProfileState current = requireProfileState();
        if (!current.waypointMutations.tryBegin(
                current.writer.waypointIdle(),
                current.mutationGate.profileActionPending()
        )) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
            throw new IllegalStateException("A waypoint mutation or profile action is already in flight");
        }
        if (current.waypointRepairPending) {
            current.waypointMutations.cancel();
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
            throw new IllegalStateException("Waypoint recovery repair is pending");
        }
        WaypointService previousAuthority = current.waypoints;
        WaypointService appliedAuthority = previousAuthority.copyPreservingUndo();
        WaypointData previous = current.waypointSnapshot;
        WaypointData applied;
        CoalescingProfileWriter.WaypointSaveReceipt save;
        try {
            mutation.accept(appliedAuthority);
            applied = appliedAuthority.snapshot();
            if (applied.equals(previous)) {
                current.waypointMutations.complete(CoalescingProfileWriter.WaypointPersistence.COMMITTED);
                return new WaypointUpdate(
                        current,
                        previousAuthority,
                        previousAuthority,
                        previous,
                        applied,
                        CompletableFuture.completedFuture(WaypointPersistence.COMMITTED)
                );
            }
            current.waypoints = appliedAuthority;
            current.waypointSnapshot = applied;
            advanceStateRevision(true);
            save = current.writer.saveWaypointsWithReceipt(applied);
        } catch (RuntimeException failure) {
            current.waypoints = previousAuthority;
            current.waypointSnapshot = previous;
            current.waypointMutations.cancel();
            throw failure;
        }
        if (!save.accepted()) {
            restoreWaypointAuthority(current, previousAuthority, previous);
            current.waypointMutations.cancel();
            throw new IllegalStateException("Waypoint persistence was rejected");
        }
        observeWaypointReceipt(current, save);
        CompletableFuture<WaypointPersistence> persisted = save.completion().thenApply(status -> switch (status) {
            case COMMITTED -> WaypointPersistence.COMMITTED;
            case NOT_RECORDED -> WaypointPersistence.NOT_RECORDED;
        });
        return new WaypointUpdate(
                current,
                previousAuthority,
                appliedAuthority,
                previous,
                applied,
                persisted
        );
    }

    /** Restores the exact pre-mutation snapshot after a receipt proves no waypoint JSON was written. */
    public boolean restoreWaypointsAfterFailedPersistence(WaypointUpdate update) {
        requireClientThread();
        Objects.requireNonNull(update, "update");
        ProfileState current = requireProfileState();
        if (current != update.owner
                || current.waypoints != update.appliedAuthority
                || !current.waypointSnapshot.equals(update.applied)
                || !current.waypointMutations.rollbackRequired()
                || !current.writer.waypointIdle()) {
            return false;
        }
        restoreWaypointAuthority(current, update.previousAuthority, update.previous);
        current.waypointMutations.rollbackComplete();
        return true;
    }

    private void restoreWaypointAuthority(
            ProfileState current,
            WaypointService previousAuthority,
            WaypointData previous
    ) {
        current.waypoints = previousAuthority;
        current.waypointSnapshot = previous;
        advanceStateRevision(true);
    }

    /** Clears panel-scoped undo state without creating a persisted waypoint revision. */
    public void clearWaypointUndo() {
        requireClientThread();
        ProfileState current = profile;
        if (current != null) {
            current.waypoints.closePanel();
        }
    }

    public ProfileActionReceipt<ProfileCatalogEntry> createProfile(String displayName) throws IOException {
        requireClientThread();
        ScopeState currentScope = requireWritableCatalog();
        ProfileCatalogService candidate = new ProfileCatalogService(currentScope.catalogSnapshot);
        ProfileCatalogEntry created = candidate.create(displayName, clock.millis());
        return beginProfileAction(
                ProfileActionKind.CREATE,
                currentScope,
                candidate.snapshot(),
                created,
                created.manualProfileId()
        );
    }

    public ProfileActionReceipt<ProfileCatalogEntry> switchProfile(String manualProfileId) throws IOException {
        requireClientThread();
        ScopeState currentScope = requireWritableCatalog();
        ProfileCatalogService candidate = new ProfileCatalogService(currentScope.catalogSnapshot);
        candidate.switchTo(manualProfileId);
        ProfileCatalogEntry selected = candidate.selectedProfile();
        String targetProfile = selected.manualProfileId().equals(requireProfileState().manualProfileId)
                ? null
                : selected.manualProfileId();
        return beginProfileAction(
                ProfileActionKind.SWITCH,
                currentScope,
                candidate.snapshot(),
                selected,
                targetProfile
        );
    }

    public ProfileActionReceipt<ProfileCatalogEntry> renameProfile(
            String manualProfileId,
            String displayName
    ) {
        requireClientThread();
        ScopeState currentScope = requireWritableCatalog();
        ProfileCatalogService candidate = new ProfileCatalogService(currentScope.catalogSnapshot);
        ProfileCatalogEntry renamed = candidate.rename(manualProfileId, displayName, clock.millis());
        return beginProfileAction(
                ProfileActionKind.RENAME,
                currentScope,
                candidate.snapshot(),
                renamed,
                null
        );
    }

    public ProfileActionReceipt<ProfileCatalogEntry> archiveProfile(String manualProfileId) throws IOException {
        requireClientThread();
        ScopeState currentScope = requireWritableCatalog();
        ProfileCatalogService candidate = new ProfileCatalogService(currentScope.catalogSnapshot);
        ProfileCatalogEntry archived = candidate.archive(manualProfileId, clock.millis());
        String selected = candidate.selectedProfile().manualProfileId();
        String targetProfile = selected.equals(requireProfileState().manualProfileId) ? null : selected;
        return beginProfileAction(
                ProfileActionKind.ARCHIVE,
                currentScope,
                candidate.snapshot(),
                archived,
                targetProfile
        );
    }

    public ProfileActionReceipt<ProfileCatalogEntry> unarchiveProfile(String manualProfileId) {
        requireClientThread();
        ScopeState currentScope = requireWritableCatalog();
        ProfileCatalogService candidate = new ProfileCatalogService(currentScope.catalogSnapshot);
        ProfileCatalogEntry restored = candidate.unarchive(manualProfileId, clock.millis());
        return beginProfileAction(
                ProfileActionKind.UNARCHIVE,
                currentScope,
                candidate.snapshot(),
                restored,
                null
        );
    }

    public boolean profileActionPending() {
        requireClientThread();
        return activeProfileAction != null;
    }

    /** Fabric ClientChunkEvents load hook. It only marks work; the per-tick preset owns capture. */
    public void onChunkLoaded(ClientWorld world, WorldChunk chunk) {
        requireClientThread();
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(chunk, "chunk");
        DimensionRuntime current = runtime;
        ProfileState currentProfile = profile;
        if (!matchesActiveWorld(current, world) || currentProfile == null || chunk.getWorld() != world) {
            return;
        }
        enqueueLoadedChunk(current, currentProfile, chunk.getPos());
    }

    public void onChunkUnloaded(ClientWorld world, WorldChunk chunk) {
        requireClientThread();
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(chunk, "chunk");
        DimensionRuntime current = runtime;
        if (matchesActiveWorld(current, world)) {
            current.caveLayers.remove(chunk.getPos());
        }
    }

    /** O(1)-amortized Mixin callback. It never throws back into the injected vanilla method. */
    public void onBlockDirty(ClientWorld world, BlockPos position) {
        try {
            if (!client.isOnThread() || world == null || position == null) {
                diagnostics.record(SessionErrorCode.DIRTY_SIGNAL_FAILED);
                return;
            }
            DimensionRuntime current = runtime;
            if (!matchesActiveWorld(current, world)) {
                return;
            }
            ProfileState currentProfile = profile;
            if (currentProfile != null) {
                enqueueBlockChange(current, currentProfile, new ChunkPos(position), position.getY());
            }
        } catch (RuntimeException failure) {
            diagnostics.record(SessionErrorCode.DIRTY_SIGNAL_FAILED);
        }
    }

    public void onEntityLoaded(Entity entity) {
        requireClientThread();
        Objects.requireNonNull(entity, "entity");
        if (runtime != null && entity.getWorld() == client.world) {
            radarTracker.onEntityLoaded(entity);
        }
    }

    public void onEntityUnloaded(Entity entity) {
        requireClientThread();
        Objects.requireNonNull(entity, "entity");
        radarTracker.onEntityUnloaded(entity);
    }

    public void onWorldChanged(ClientWorld world) {
        requireClientThread();
        if (world == null || profile == null || world != client.world) {
            return;
        }
        String nextDimension = dimensionId(world);
        DimensionRuntime current = runtime;
        if (current == null || !current.dimensionId.equals(nextDimension)) {
            switchDimension(nextDimension);
        }
    }

    public void tick() {
        requireClientThread();
        ProfileState currentProfile = profile;
        ClientWorld world = client.world;
        ClientPlayerEntity player = client.player;
        if (currentProfile == null || world == null || player == null) {
            return;
        }
        boolean automaticWaypointWriteFinished = processAutomaticWaypointPersistence(currentProfile);
        if (!automaticWaypointWriteFinished) {
            tryStartQueuedDeath(currentProfile);
        }
        onWorldChanged(world);
        updateAutomaticCaveDetection(world, player, currentProfile.config);
        refreshLayerFromPlayer();
        DimensionRuntime current = runtime;
        if (current == null) {
            return;
        }

        SessionWorkBudget budget = SessionWorkBudget.forPreset(currentProfile.config.performancePreset());
        boolean fullRate = presentationActive;
        int chunkBudget = budget.chunkSnapshotsOn(tick, fullRate);
        if (dirtyChunks.consumeReconciliationRequest()) {
            restartLoadedChunkSweep(player);
        }
        seedLoadedChunks(world, current, currentProfile, chunkBudget);
        for (int index = 0; index < chunkBudget; index++) {
            Optional<DirtyChunkQueue.Work> next = dirtyChunks.poll();
            if (next.isEmpty()) {
                break;
            }
            DirtyChunkQueue.Work work = next.orElseThrow();
            ChunkPos position = new ChunkPos(work.chunkX(), work.chunkZ());
            MapLayer layer = work.layer();
            if (!captureAllowed(current, layer, currentProfile.config)) {
                continue;
            }
            try {
                Optional<ChunkMapSnapshot> captured = currentProfile.snapshotter.captureIfLoaded(
                        current.generation,
                        currentProfile.identity.profileId(),
                        current.dimensionId,
                        layer,
                        position.x,
                        position.z
                );
                if (captured.isPresent()) {
                    trackCaveLayer(current, position, layer);
                    submitSnapshot(current, captured.orElseThrow());
                } else {
                    unavailableSnapshots++;
                }
            } catch (RuntimeException failure) {
                unavailableSnapshots++;
                diagnostics.record(SessionErrorCode.SNAPSHOT_FAILED);
            }
        }

        if (!currentProfile.config.entityRadarEnabled()) {
            radarSnapshot = List.of();
        } else if (budget.refreshRadarOn(tick, fullRate)) {
            radarSnapshot = radarTracker.snapshot(
                    player,
                    currentProfile.config.radarRangeBlocks(),
                    currentProfile.config.fairPlayMode(),
                    currentProfile.config.radar().filter()
            );
        }
        if (deathEdges.update(player.isDead())) {
            recordDeath(player, current.dimensionId);
        }
        tick++;
    }

    public Optional<MapTileSnapshot> activeTile(MapTileKey key) {
        requireClientThread();
        Objects.requireNonNull(key, "key");
        DimensionRuntime current = runtime;
        ProfileState currentProfile = profile;
        if (!acceptsTileKey(current, currentProfile, key)) {
            return Optional.empty();
        }
        return currentProfile.repository.active(key);
    }

    public CompletableFuture<Optional<MapTileSnapshot>> requestTile(MapTileKey key) {
        requireClientThread();
        Objects.requireNonNull(key, "key");
        DimensionRuntime current = runtime;
        ProfileState currentProfile = profile;
        if (!acceptsTileKey(current, currentProfile, key)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        long expectedGeneration = current.generation;
        MapTileRepository expectedRepository = currentProfile.repository;
        return expectedRepository.load(key).thenApply(tile -> current.isActive(expectedGeneration)
                ? tile
                : Optional.empty());
    }

    public SessionSnapshot snapshot() {
        requireClientThread();
        ProfileState currentProfile = profile;
        ScopeState currentScope = scope;
        DimensionRuntime currentRuntime = runtime;
        ClientPlayerEntity player = client.player;
        SessionErrorSnapshot errorSnapshot = diagnostics.snapshot();
        long tileFailures = errorSnapshot.count(SessionErrorCode.TILE_IO_FAILED)
                + errorSnapshot.count(SessionErrorCode.TILE_SCHEMA_UNSUPPORTED);

        MapConfig currentConfig = currentProfile == null ? MapConfig.defaults() : currentProfile.config;
        WaypointData waypointData = currentProfile == null
                ? WaypointData.empty()
                : currentProfile.waypointSnapshot;
        boolean active = lifecycle.state() == SessionLifecycle.State.OPEN
                && currentProfile != null
                && currentRuntime != null
                && player != null;

        SessionSnapshot.PipelineMetrics pipelineMetrics = currentRuntime == null
                ? SessionSnapshot.PipelineMetrics.empty()
                : new SessionSnapshot.PipelineMetrics(
                        true,
                        currentRuntime.pipeline.processedJobs(),
                        currentRuntime.pipeline.queuedJobs(),
                        currentRuntime.pipeline.droppedJobs()
                );
        SessionSnapshot.RepositoryMetrics repositoryMetrics = currentRuntime == null
                ? SessionSnapshot.RepositoryMetrics.empty(
                        currentConfig.activeCacheBytes(),
                        currentConfig.diskCacheBytes(),
                        tileFailures
                )
                : new SessionSnapshot.RepositoryMetrics(
                        currentRuntime.repository.activeTileCount(),
                        currentRuntime.repository.activeBytes(),
                        currentConfig.activeCacheBytes(),
                        currentConfig.diskCacheBytes(),
                        currentRuntime.repository.loads(),
                        currentRuntime.repository.saves(),
                        currentRuntime.repository.recoveries(),
                        currentRuntime.repository.queuedLoads(),
                        currentRuntime.repository.inFlightLoads(),
                        currentRuntime.repository.queuedSaves(),
                        currentRuntime.repository.droppedLoads(),
                        currentRuntime.repository.droppedSaves(),
                        tileFailures
                );
        SessionSnapshot.DirtyMetrics dirtyMetrics = currentRuntime == null
                ? SessionSnapshot.DirtyMetrics.empty()
                : new SessionSnapshot.DirtyMetrics(
                        dirtyChunks.size(),
                        dirtyChunks.coalesced(),
                        dirtyChunks.dropped(),
                        capturedSnapshots,
                        unavailableSnapshots
                );

        return new SessionSnapshot(
                lifecycle.generation(),
                stateRevision,
                waypointRevision,
                active,
                currentProfile == null
                        ? Optional.empty()
                        : Optional.of(currentProfile.identity.profileId()),
                currentScope == null
                        ? Optional.empty()
                        : Optional.of(currentScope.catalog.selectedProfile().manualProfileId()),
                currentScope == null ? List.of() : currentScope.catalogSnapshot.profiles(),
                currentRuntime == null ? Optional.empty() : Optional.of(currentRuntime.dimensionId),
                currentRuntime == null ? Optional.empty() : Optional.of(currentRuntime.layer),
                active
                        ? Optional.of(new SessionSnapshot.PlayerPosition(
                                player.getX(), player.getY(), player.getZ(), player.getYaw()
                        ))
                        : Optional.empty(),
                currentConfig,
                currentRuntime == null ? List.of() : radarSnapshot,
                waypointData.waypoints(),
                waypointData.customGroups(),
                waypointData.latestDeath(),
                pipelineMetrics,
                repositoryMetrics,
                dirtyMetrics,
                currentRuntime == null ? 0 : currentRuntime.caveLayers.chunkCount(),
                currentRuntime == null ? 0 : currentRuntime.caveLayers.layerCount(),
                recoveryPending(currentScope, currentProfile),
                errorSnapshot.latestErrorCode(),
                errorSnapshot
        );
    }

    public void disconnect() {
        requireClientThread();
        disconnectInternal();
    }

    @Override
    public void close() {
        requireClientThread();
        disconnectInternal();
    }

    /** Process-shutdown hook; reconnects intentionally keep the single preparation worker alive. */
    public void shutdownPreparations() {
        requireClientThread();
        invalidateProfileAction();
        preparationExecutor.shutdownNow();
    }

    public boolean awaitPreparationShutdown(long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(unit, "unit");
        if (timeout < 0L) {
            throw new IllegalArgumentException("timeout cannot be negative");
        }
        boolean terminated = preparationExecutor.awaitTermination(timeout, unit);
        if (!terminated) {
            diagnostics.record(SessionErrorCode.PROFILE_PREPARATION_SHUTDOWN_TIMEOUT);
        }
        return terminated;
    }

    private ProfileActionReceipt<ProfileCatalogEntry> beginProfileAction(
            ProfileActionKind kind,
            ScopeState expectedScope,
            ProfileCatalog candidateCatalog,
            ProfileCatalogEntry result,
            String targetProfileId
    ) {
        ProfileState expectedProfile = requireProfileState();
        long operationId = nextProfileActionId();
        CompletableFuture<ProfileActionOutcome<ProfileCatalogEntry>> outcome = new CompletableFuture<>();
        if (activeProfileAction != null
                || expectedProfile.waypointMutations.pending()
                || !expectedProfile.writer.waypointIdle()
                || !expectedProfile.mutationGate.tryBeginProfileAction(
                pendingDrain.isDone(),
                expectedProfile.writer.configIdle(),
                expectedProfile.writer.catalogIdle()
        )) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
            outcome.complete(ProfileActionOutcome.rejected());
            return new ProfileActionReceipt<>(operationId, kind, false, outcome);
        }

        ProfileActionReceipt<ProfileCatalogEntry> receipt =
                new ProfileActionReceipt<>(operationId, kind, true, outcome);
        ActiveProfileAction action = new ActiveProfileAction(
                receipt,
                expectedScope,
                expectedProfile,
                lifecycle.generation(),
                candidateCatalog,
                result,
                targetProfileId
        );
        activeProfileAction = action;
        if (targetProfileId == null) {
            persistCandidateCatalog(action);
            return receipt;
        }

        ConfigPreparationState configState = new ConfigPreparationState(
                globalConfigStore,
                globalConfig,
                globalConfigInitialized,
                globalConfigRepairPending
        );
        ScopeState preparedScope = expectedScope.detached(candidateCatalog);
        action.configState = configState;
        try {
            action.preparation = CompletableFuture.supplyAsync(() -> {
                try {
                    return loadProfile(configState, preparedScope, targetProfileId);
                } catch (IOException failure) {
                    throw new CompletionException(failure);
                }
            }, preparationExecutor);
        } catch (RuntimeException schedulingFailure) {
            failProfileAction(action, schedulingFailure);
            return receipt;
        }
        action.preparation.whenComplete((prepared, failure) -> runOnClientThread(
                () -> finishProfilePreparation(action, prepared, failure)
        ));
        return receipt;
    }

    private void finishProfilePreparation(
            ActiveProfileAction action,
            PreparedProfile prepared,
            Throwable failure
    ) {
        if (activeProfileAction != action) {
            return;
        }
        if (failure != null) {
            failProfileAction(action, unwrapCompletionFailure(failure));
            return;
        }
        if (!matchesProfileActionContext(action) || client.world == null || client.player == null) {
            staleProfileAction(action);
            return;
        }

        try {
            action.preparedProfile = prepared;
            action.stagedProfile = prepared.startWriter(
                    client,
                    action.expectedScope.catalogStore,
                    profileStoreWrites,
                    diagnostics
            );
            String dimensionId = dimensionId(client.world);
            MapLayer layer = MapLayerPolicy.selectLive(
                    dimensionId,
                    client.player.getBlockY(),
                    action.stagedProfile.config,
                    false
            );
            action.stagedGeneration = lifecycle.nextOpenContextGeneration();
            action.stagedRuntime = createRuntime(
                    action.stagedGeneration,
                    action.stagedProfile,
                    dimensionId,
                    layer
            );
            action.preparedGlobalConfig = ConfigScopes.globalProjection(action.stagedProfile.config);
            action.preparedServerConfig = ConfigScopes.serverProjection(action.stagedProfile.config);
            persistCandidateCatalog(action);
        } catch (RuntimeException stagingFailure) {
            failProfileAction(action, stagingFailure);
        }
    }

    private void persistCandidateCatalog(ActiveProfileAction action) {
        if (activeProfileAction != action || !matchesProfileActionContext(action)) {
            staleProfileAction(action);
            return;
        }
        CoalescingProfileWriter.CatalogSaveReceipt save;
        try {
            save = action.expectedProfile.writer.saveCatalogWithReceipt(action.candidateCatalog);
        } catch (RuntimeException failure) {
            failProfileAction(action, failure);
            return;
        }
        if (!save.accepted()) {
            failProfileAction(action, new IOException("MMAP-PROFILE-CATALOG-WRITER-BUSY"));
            return;
        }
        save.completion().whenComplete((saved, failure) -> runOnClientThread(
                () -> finishCatalogPersistence(action, saved, failure)
        ));
    }

    private void finishCatalogPersistence(
            ActiveProfileAction action,
            Boolean saved,
            Throwable failure
    ) {
        if (activeProfileAction != action) {
            return;
        }
        if (failure != null || !Boolean.TRUE.equals(saved)) {
            failProfileAction(
                    action,
                    failure == null
                            ? new IOException("MMAP-PROFILE-CATALOG-SAVE-FAILED")
                            : unwrapCompletionFailure(failure)
            );
            return;
        }
        if (!matchesProfileActionContext(action)) {
            staleProfileAction(action);
            return;
        }
        if (action.targetProfileId == null) {
            action.expectedScope.catalog = action.candidateCatalogService;
            action.expectedScope.catalogSnapshot = action.candidateCatalog;
            advanceStateRevision(false);
            completeProfileAction(action, ProfileActionOutcome.committed(action.result));
            return;
        }
        commitPreparedProfileAction(action);
    }

    private void commitPreparedProfileAction(ActiveProfileAction action) {
        if (action.stagedProfile == null
                || action.stagedRuntime == null
                || action.preparedProfile == null
                || action.configState == null
                || action.preparedGlobalConfig == null
                || action.preparedServerConfig == null) {
            failProfileAction(action, new IllegalStateException("Prepared profile resources are incomplete"));
            return;
        }
        if (!lifecycle.commitOpenContextGeneration(
                action.expectedGeneration,
                action.stagedGeneration
        )) {
            staleProfileAction(action);
            return;
        }

        ProfileState oldProfile = action.expectedProfile;
        DimensionRuntime oldRuntime = runtime;
        ProfileState nextProfile = action.stagedProfile;
        DimensionRuntime nextRuntime = action.stagedRuntime;
        action.stagedProfile = null;
        action.stagedRuntime = null;

        // Commit point: every object and derived value below was validated/constructed before the
        // durable catalog write. From here onward only client-thread reference/value publication
        // occurs; post-commit cleanup is isolated and can no longer strand the receipt.
        action.expectedScope.catalog = action.candidateCatalogService;
        action.expectedScope.catalogSnapshot = action.candidateCatalog;
        action.expectedScope.serverConfig = action.preparedServerConfig;
        action.expectedScope.serverConfigInitialized = true;
        globalConfigStore = action.configState.globalConfigStore;
        globalConfig = action.preparedGlobalConfig;
        globalConfigInitialized = true;
        globalConfigRepairPending = action.configState.globalConfigRepairPending;
        ClientPlayerEntity switchingPlayer = client.player;
        boolean deathSinceLastTick = switchingPlayer != null
                && observeDeathBeforeVolatileReset(deathEdges, switchingPlayer.isDead());
        // A death can be observed while the non-pausing profile screen waits for preparation and
        // catalog persistence. The profile-action gate intentionally prevents writing it through
        // the old writer; hand the single newest value to the committed profile before the old
        // profile is unpublished and closed. Failed/stale actions never reach this commit point,
        // so their queued death remains owned by the still-active old profile.
        oldProfile.queuedDeaths.handoffLatestTo(
                nextProfile.queuedDeaths,
                nextProfile.waypointSnapshot.latestDeath()
        );
        profile = nextProfile;
        runtime = nextRuntime;
        if (deathSinceLastTick) {
            try {
                // The profile commit callback can run before END_CLIENT_TICK observes the death.
                // Queue that edge on the newly committed profile before resetVolatileState marks
                // the current dead state as the new baseline.
                recordDeath(switchingPlayer, nextRuntime.dimensionId);
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
            }
        }
        advanceStateRevision(false);
        try {
            resetVolatileState(client.player != null && client.player.isDead());
        } catch (RuntimeException failure) {
            // The catalog is already durable and the new runtime is active. Volatile warm-up is
            // best effort and must never strand the operation or roll back persistent selection.
            diagnostics.record(SessionErrorCode.SNAPSHOT_FAILED);
        }
        try {
            queueConfigNormalization(nextProfile, action.preparedProfile.configScopeNormalizationNeeded);
        } catch (RuntimeException failure) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
        }
        if (oldRuntime != null) {
            try {
                oldRuntime.close();
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.PIPELINE_FAILED);
            }
        }
        try {
            appendDrain(oldProfile.closeAndDrain());
        } catch (RuntimeException failure) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
        }
        completeProfileAction(action, ProfileActionOutcome.committed(action.result));
    }

    private boolean matchesProfileActionContext(ActiveProfileAction action) {
        return activeProfileAction == action
                && scope == action.expectedScope
                && profile == action.expectedProfile
                && lifecycle.matches(action.expectedGeneration);
    }

    private void failProfileAction(ActiveProfileAction action, Throwable failure) {
        closeStagedProfileAction(action);
        completeProfileAction(action, ProfileActionOutcome.failed(failure));
    }

    private void staleProfileAction(ActiveProfileAction action) {
        closeStagedProfileAction(action);
        completeProfileAction(action, ProfileActionOutcome.stale());
    }

    private void completeProfileAction(
            ActiveProfileAction action,
            ProfileActionOutcome<ProfileCatalogEntry> result
    ) {
        if (activeProfileAction != action) {
            return;
        }
        activeProfileAction = null;
        action.expectedProfile.mutationGate.completeProfileAction();
        action.receipt.outcome().complete(result);
    }

    private void closeStagedProfileAction(ActiveProfileAction action) {
        DimensionRuntime stagedRuntime = action.stagedRuntime;
        action.stagedRuntime = null;
        if (stagedRuntime != null) {
            try {
                stagedRuntime.close();
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.PIPELINE_FAILED);
            }
        }
        ProfileState stagedProfile = action.stagedProfile;
        action.stagedProfile = null;
        if (stagedProfile != null) {
            try {
                appendDrain(stagedProfile.closeAndDrain());
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
            }
        }
    }

    private void invalidateProfileAction() {
        ActiveProfileAction action = activeProfileAction;
        if (action == null) {
            return;
        }
        activeProfileAction = null;
        action.expectedProfile.mutationGate.completeProfileAction();
        if (action.preparation != null) {
            action.preparation.cancel(false);
        }
        closeStagedProfileAction(action);
        action.receipt.outcome().complete(ProfileActionOutcome.stale());
    }

    private long nextProfileActionId() {
        nextProfileActionId = nextProfileActionId == Long.MAX_VALUE ? 1L : nextProfileActionId + 1L;
        return nextProfileActionId;
    }

    private void observeConfigReceipt(
            ProfileState owner,
            CoalescingProfileWriter.ConfigSaveReceipt receipt
    ) {
        if (!receipt.accepted()) {
            owner.mutationGate.completeConfig(CoalescingProfileWriter.ConfigPersistence.NOT_RECORDED);
            return;
        }
        receipt.completion().whenComplete((persistence, failure) -> runOnClientThread(() ->
                owner.mutationGate.completeConfig(failure == null
                        ? persistence
                        : CoalescingProfileWriter.ConfigPersistence.NOT_RECORDED)
        ));
    }

    private void observeWaypointReceipt(
            ProfileState owner,
            CoalescingProfileWriter.WaypointSaveReceipt receipt
    ) {
        receipt.completion().whenComplete((persistence, failure) -> runOnClientThread(() ->
                owner.waypointMutations.complete(failure == null
                        ? persistence
                        : CoalescingProfileWriter.WaypointPersistence.NOT_RECORDED)
        ));
    }

    private void queueConfigNormalization(ProfileState owner, boolean needed) {
        if (!needed || owner.configRepairPending
                || !owner.mutationGate.tryBeginConfig(owner.writer.configIdle())) {
            return;
        }
        observeConfigReceipt(owner, owner.writer.saveConfigWithReceipt(owner.config));
    }

    private void runOnClientThread(Runnable task) {
        if (client.isOnThread()) {
            task.run();
        } else {
            client.execute(task);
        }
    }

    private static Throwable unwrapCompletionFailure(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private PreparedProfile loadProfile(
            ConfigPreparationState configState,
            ScopeState currentScope,
            String manualProfileId
    ) throws IOException {
        ProfileIdentity identity = ProfileIdentity.forManualProfile(
                currentScope.salt,
                currentScope.playerScope,
                manualProfileId
        );
        Path directory = profilePaths.profileDirectory(identity);
        MapConfigStore configStore = new MapConfigStore(directory);
        ScopedConfigTransactionStore configTransactionStore = new ScopedConfigTransactionStore(directory);
        WaypointStore waypointStore = new WaypointStore(directory);
        MapConfigStore.LoadResult configLoad = configStore.load();
        ScopedConfigTransactionStore.LoadResult transactionLoad = configTransactionStore.load();
        WaypointStore.LoadResult waypointLoad = waypointStore.load();
        Optional<ScopedConfigTransactionStore.Transaction> pendingTransaction = transactionLoad.transaction()
                .filter(ScopedConfigTransactionStore.Transaction::pending);
        boolean durableConfigTransactionPending = pendingTransaction.isPresent();
        if (pendingTransaction.isPresent()) {
            ScopedConfigTransactionStore.Transaction transaction = pendingTransaction.orElseThrow();
            MapConfig replay = transaction.config();
            MapConfig replayGlobal = ConfigScopes.globalProjection(replay);
            MapConfig replayServer = ConfigScopes.serverProjection(replay);
            MapConfig replayProfile = ConfigScopes.profileProjection(replay);
            boolean repairBlocked = transactionLoad.repairPending()
                    || configLoad.repairPending()
                    || configState.globalConfigRepairPending
                    || currentScope.serverConfigRepairPending;

            boolean applyGlobal = transaction.transactionId().isPresent()
                    ? revisionAllowsReplay(
                            transaction,
                            configState.globalConfigStore.revisionToken(),
                            transaction.baseGlobalRevision()
                    )
                    : !configState.globalConfigInitialized || configState.globalConfig.equals(replayGlobal);
            boolean applyServer = transaction.transactionId().isPresent()
                    ? revisionAllowsReplay(
                            transaction,
                            currentScope.serverConfigStore.revisionToken(),
                            transaction.baseServerRevision()
                    )
                    : !currentScope.serverConfigInitialized || currentScope.serverConfig.equals(replayServer);
            boolean applyProfile = transaction.transactionId().isEmpty() || revisionAllowsReplay(
                    transaction,
                    configStore.revisionToken(),
                    transaction.baseProfileRevision()
            );

            if (applyGlobal) {
                configState.globalConfig = replayGlobal;
                configState.globalConfigInitialized = true;
                if (!repairBlocked) {
                    saveReplayedConfig(configState.globalConfigStore, replayGlobal, transaction);
                }
            }
            if (applyServer) {
                currentScope.serverConfig = replayServer;
                currentScope.serverConfigInitialized = true;
                if (!repairBlocked) {
                    saveReplayedConfig(currentScope.serverConfigStore, replayServer, transaction);
                }
            }
            if (applyProfile) {
                if (!repairBlocked) {
                    saveReplayedConfig(configStore, replayProfile, transaction);
                }
                configLoad = new MapConfigStore.LoadResult(
                        replayProfile,
                        configLoad.recoveredFromBackup(),
                        configLoad.repairPending()
                );
            }
            if (!repairBlocked) {
                configTransactionStore.markCommitted(transaction);
                durableConfigTransactionPending = false;
            }
        }
        MapConfig serverSource = currentScope.serverConfigInitialized
                ? currentScope.serverConfig
                : configLoad.config();
        MapConfig globalSource = configState.globalConfigInitialized
                ? configState.globalConfig
                : configLoad.config();
        MapConfig merged = ConfigScopes.merge(globalSource, serverSource, configLoad.config());
        boolean scopeNormalizationNeeded = !configState.globalConfigInitialized
                || !configState.globalConfig.equals(ConfigScopes.globalProjection(merged))
                || !configLoad.config().equals(ConfigScopes.profileProjection(merged))
                || !currentScope.serverConfigInitialized
                || !currentScope.serverConfig.equals(ConfigScopes.serverProjection(merged));
        return new PreparedProfile(
                manualProfileId,
                identity,
                dataRoot.resolve("tiles"),
                configStore,
                configState.globalConfigStore,
                currentScope.serverConfigStore,
                configTransactionStore,
                waypointStore,
                merged,
                new WaypointService(waypointLoad.data()),
                configLoad.repairPending()
                        || configState.globalConfigRepairPending
                        || currentScope.serverConfigRepairPending
                        || transactionLoad.repairPending(),
                waypointLoad.repairPending(),
                scopeNormalizationNeeded,
                durableConfigTransactionPending
        );
    }

    private static boolean revisionAllowsReplay(
            ScopedConfigTransactionStore.Transaction transaction,
            Optional<String> currentRevision,
            Optional<String> baseRevision
    ) {
        Optional<String> transactionId = transaction.transactionId();
        return transactionId.isPresent()
                && (currentRevision.equals(transactionId) || currentRevision.equals(baseRevision));
    }

    private static void saveReplayedConfig(
            MapConfigStore store,
            MapConfig config,
            ScopedConfigTransactionStore.Transaction transaction
    ) throws IOException {
        if (transaction.transactionId().isPresent()) {
            store.saveWithRevision(config, transaction.transactionId().orElseThrow());
        } else {
            store.save(config);
        }
    }

    private DimensionRuntime createRuntime(
            long generation,
            ProfileState currentProfile,
            String dimensionId,
            MapLayer layer
    ) {
        MapPipeline pipeline = new MapPipeline(
                generation,
                currentProfile.repository,
                currentProfile.config.detailedRendering(),
                false,
                failure -> diagnostics.record(SessionErrorCode.PIPELINE_FAILED),
                snapshot -> client.execute(() -> retryRejectedLoad(generation, snapshot))
        );
        return new DimensionRuntime(generation, dimensionId, layer, currentProfile.repository, pipeline);
    }

    private void switchDimension(String nextDimension) {
        ProfileState currentProfile = requireProfileState();
        ClientPlayerEntity player = requirePlayer();
        long generation = lifecycle.invalidateOpenContext();
        closeRuntime();
        MapLayer layer = MapLayerPolicy.selectLive(
                nextDimension,
                player.getBlockY(),
                currentProfile.config,
                false
        );
        runtime = createRuntime(generation, currentProfile, nextDimension, layer);
        resetVolatileState(player.isDead());
    }

    private void rebuildCurrentRuntime() {
        DimensionRuntime current = runtime;
        if (current == null) {
            return;
        }
        String dimensionId = current.dimensionId;
        ProfileState currentProfile = requireProfileState();
        ClientPlayerEntity player = requirePlayer();
        long generation = lifecycle.invalidateOpenContext();
        closeRuntime();
        MapLayer layer = MapLayerPolicy.selectLive(
                dimensionId,
                player.getBlockY(),
                currentProfile.config,
                false
        );
        runtime = createRuntime(generation, currentProfile, dimensionId, layer);
        resetVolatileState(player.isDead());
    }

    private void refreshLayerFromPlayer() {
        DimensionRuntime current = runtime;
        ProfileState currentProfile = profile;
        ClientPlayerEntity player = client.player;
        if (current == null || currentProfile == null || player == null) {
            return;
        }
        if (currentProfile.config.fairPlayMode()
                || !MapLayerPolicy.OVERWORLD.equals(current.dimensionId)) {
            current.automaticCaveDetector.reset();
        }
        MapLayer next = MapLayerPolicy.selectLive(
                current.dimensionId,
                player.getBlockY(),
                currentProfile.config,
                current.automaticCaveDetector.caveActive()
        );
        if (!next.equals(current.layer)) {
            current.layer = next;
            // The old layer can leave hundreds of FIFO entries ahead of the newly selected view.
            // Clear only the client-thread dirty accumulator; the bounded sweep immediately
            // rebuilds all currently loaded surface/current-layer work without touching chunks.
            dirtyChunks.clear();
            restartLoadedChunkSweep(player);
            dirtyChunks.offer(player.getChunkPos().x, player.getChunkPos().z, next);
            trackCaveLayer(current, player.getChunkPos(), next);
        }
    }

    private void updateAutomaticCaveDetection(
            ClientWorld world,
            ClientPlayerEntity player,
            MapConfig config
    ) {
        DimensionRuntime current = runtime;
        if (current == null
                || !MapLayerPolicy.OVERWORLD.equals(current.dimensionId)
                || config.fairPlayMode()
                || tick % AutomaticCaveDetector.SAMPLE_INTERVAL_TICKS != 0L) {
            return;
        }
        current.automaticCaveDetector.observe(probeRoofCoverage(world, player));
    }

    /**
     * Reads only the player's already-loaded 3x3 column neighborhood on the client thread.
     * Leaves are ignored; the center plus a five-column majority allows normal roofs and cave
     * ceilings while a single log or open-center ravine cannot trigger cave presentation.
     */
    private static AutomaticCaveDetector.Observation probeRoofCoverage(
            ClientWorld world,
            ClientPlayerEntity player
    ) {
        int minimumY = Math.max(world.getBottomY(), (int) Math.floor(player.getBoundingBox().maxY));
        int maximumY = world.getTopYInclusive();
        if (minimumY > maximumY) {
            return AutomaticCaveDetector.Observation.OPEN;
        }

        int centerX = player.getBlockX();
        int centerZ = player.getBlockZ();
        int coveredColumns = 0;
        boolean centerCovered = false;
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        for (int offsetX = -1; offsetX <= 1; offsetX++) {
            int blockX = centerX + offsetX;
            for (int offsetZ = -1; offsetZ <= 1; offsetZ++) {
                int blockZ = centerZ + offsetZ;
                if (!world.isChunkLoaded(Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16))) {
                    return AutomaticCaveDetector.Observation.UNAVAILABLE;
                }
                int columnMaximumY = Math.min(
                        maximumY,
                        world.getTopY(Heightmap.Type.MOTION_BLOCKING, blockX, blockZ)
                );
                if (columnHasSolidRoof(world, cursor, blockX, blockZ, minimumY, columnMaximumY)) {
                    coveredColumns++;
                    if (offsetX == 0 && offsetZ == 0) {
                        centerCovered = true;
                    }
                }
            }
        }
        return AutomaticCaveDetector.classifyCoverage(coveredColumns, centerCovered);
    }

    private static boolean columnHasSolidRoof(
            ClientWorld world,
            BlockPos.Mutable cursor,
            int blockX,
            int blockZ,
            int minimumY,
            int maximumY
    ) {
        if (minimumY > maximumY) {
            return false;
        }
        cursor.set(blockX, minimumY, blockZ);
        if (world.isSkyVisible(cursor)) {
            return false;
        }
        for (int blockY = minimumY; blockY <= maximumY; blockY++) {
            cursor.set(blockX, blockY, blockZ);
            BlockState state = world.getBlockState(cursor);
            if (!state.isAir()
                    && !state.isIn(BlockTags.LEAVES)
                    && !state.getCollisionShape(world, cursor).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void recordDeath(ClientPlayerEntity player, String dimensionId) {
        ProfileState current = profile;
        if (current == null) {
            return;
        }
        DeathPoint death = new DeathPoint(
                dimensionId,
                player.getX(),
                player.getY(),
                player.getZ(),
                clock.millis()
        );
        current.queuedDeaths.offer(death);
        tryStartQueuedDeath(current);
    }

    /**
     * Starts at most one automatic death-point write through the same single-flight authority used
     * by UI edits. A death observed while another write is active remains in a bounded newest-wins
     * slot and therefore cannot reserve a newer writer ticket behind an optimistic UI mutation.
     */
    private void tryStartQueuedDeath(ProfileState owner) {
        if (profile != owner
                || owner.automaticWaypointMutation != null
                || owner.queuedDeaths.isEmpty()
                || owner.waypointRepairPending
                || owner.waypointMutations.pending()
                || owner.mutationGate.profileActionPending()
                || !owner.writer.waypointIdle()) {
            return;
        }
        DeathPoint death = owner.queuedDeaths.beginAttempt().orElseThrow();
        try {
            WaypointUpdate update = mutateWaypointsWithReceipt(service -> service.setLatestDeath(death));
            if (update.previous().equals(update.applied())) {
                owner.queuedDeaths.completeAttempt(death, true);
            } else {
                owner.automaticWaypointMutation = new AutomaticWaypointMutation(death, update);
            }
        } catch (RuntimeException failure) {
            owner.queuedDeaths.completeAttempt(death, false);
            // Keep the bounded latest death queued. The normal session diagnostics already owns
            // rejection/failure reporting, and a later tick may start it once the gate is idle.
        }
    }

    private boolean processAutomaticWaypointPersistence(ProfileState owner) {
        AutomaticWaypointMutation mutation = owner.automaticWaypointMutation;
        if (mutation == null || !mutation.update().persisted().isDone()) {
            return false;
        }
        WaypointPersistence persistence;
        try {
            persistence = mutation.update().persisted().join();
        } catch (CompletionException failure) {
            persistence = WaypointPersistence.NOT_RECORDED;
        }
        if (persistence == WaypointPersistence.COMMITTED) {
            owner.queuedDeaths.completeAttempt(mutation.death(), true);
            owner.automaticWaypointMutation = null;
            return true;
        }
        if (profile == owner && restoreWaypointsAfterFailedPersistence(mutation.update())) {
            // Do not remove the attempted death. If a newer death arrived meanwhile the bounded
            // slot already owns that newer value; otherwise the same death retries next tick.
            owner.queuedDeaths.completeAttempt(mutation.death(), false);
            owner.automaticWaypointMutation = null;
            return true;
        }
        return false;
    }

    private void submitSnapshot(DimensionRuntime expected, ChunkMapSnapshot snapshot) {
        if (runtime != expected || !lifecycle.matches(expected.generation)) {
            return;
        }
        if (expected.pipeline.submit(snapshot)) {
            capturedSnapshots++;
        } else if (runtime == expected && lifecycle.matches(expected.generation)) {
            // Preserve bounded capture semantics without losing a dirty chunk while the compute
            // queue is saturated. Re-offering coalesces by position and retries on a later tick.
            dirtyChunks.offer(snapshot.chunkX(), snapshot.chunkZ(), snapshot.layer());
        }
    }

    private void retryRejectedLoad(long expectedGeneration, ChunkMapSnapshot snapshot) {
        DimensionRuntime current = runtime;
        ProfileState currentProfile = profile;
        if (current == null
                || currentProfile == null
                || current.generation != expectedGeneration
                || !lifecycle.matches(expectedGeneration)
                || snapshot.sessionId() != expectedGeneration
                || !snapshot.profileId().equals(currentProfile.identity.profileId())
                || !snapshot.dimensionId().equals(current.dimensionId)
                || !captureAllowed(current, snapshot.layer(), currentProfile.config)) {
            return;
        }
        dirtyChunks.offer(snapshot.chunkX(), snapshot.chunkZ(), snapshot.layer());
    }

    private void seedLoadedChunks(
            ClientWorld world,
            DimensionRuntime current,
            ProfileState currentProfile,
            int targetLoadedChunks
    ) {
        LoadedChunkSweep sweep = loadedChunkSweep;
        if (sweep == null || sweep.finished()) {
            return;
        }
        int workPerChunk = captureAllowed(current, MapLayer.surface(), currentProfile.config) ? 1 : 0;
        if (current.layer.kind() == MapLayer.Kind.CAVE
                && captureAllowed(current, current.layer, currentProfile.config)) {
            workPerChunk++;
        }
        workPerChunk = Math.max(1, workPerChunk);
        int scheduled = 0;
        int inspected = 0;
        int inspectionBudget = Math.max(targetLoadedChunks, targetLoadedChunks * 8);
        while (scheduled < targetLoadedChunks
                && inspected < inspectionBudget
                && dirtyChunks.remainingCapacity() >= workPerChunk) {
            Optional<LoadedChunkSweep.Coordinate> next = sweep.next();
            if (next.isEmpty()) {
                break;
            }
            inspected++;
            LoadedChunkSweep.Coordinate coordinate = next.orElseThrow();
            if (!world.isChunkLoaded(coordinate.chunkX(), coordinate.chunkZ())) {
                continue;
            }
            enqueueLoadedChunk(current, currentProfile, new ChunkPos(coordinate.chunkX(), coordinate.chunkZ()));
            scheduled++;
        }
    }

    private void restartLoadedChunkSweep(ClientPlayerEntity player) {
        int radius = Math.max(2, Math.min(32, client.options.getViewDistance().getValue() + 1));
        ChunkPos center = player.getChunkPos();
        loadedChunkSweep = new LoadedChunkSweep(center.x, center.z, radius);
    }

    private void enqueueLoadedChunk(
            DimensionRuntime current,
            ProfileState currentProfile,
            ChunkPos chunk
    ) {
        MapLayer surface = MapLayer.surface();
        if (captureAllowed(current, surface, currentProfile.config)) {
            dirtyChunks.offer(chunk.x, chunk.z, surface);
        }
        if (current.layer.kind() == MapLayer.Kind.CAVE
                && captureAllowed(current, current.layer, currentProfile.config)) {
            dirtyChunks.offer(chunk.x, chunk.z, current.layer);
        }
    }

    private void enqueueBlockChange(
            DimensionRuntime current,
            ProfileState currentProfile,
            ChunkPos chunk,
            int blockY
    ) {
        MapLayer surface = MapLayer.surface();
        if (captureAllowed(current, surface, currentProfile.config)) {
            dirtyChunks.offer(chunk.x, chunk.z, surface);
        }
        if (currentProfile.config.fairPlayMode()) {
            return;
        }

        // A cave capture reads its own band, one projected band below, and one roof band above.
        // Refresh only affected bands already observed for this chunk (plus the active band),
        // keeping automatic presentation from creating arbitrary layers after unrelated updates.
        for (MapLayer layer : CaveLayerImpact.affectedByBlockChange(blockY)) {
            if (captureAllowed(current, layer, currentProfile.config)
                    && (layer.equals(current.layer) || current.caveLayers.contains(chunk, layer.index()))) {
                dirtyChunks.offer(chunk.x, chunk.z, layer);
            }
        }
    }

    private static boolean captureAllowed(DimensionRuntime current, MapLayer layer, MapConfig config) {
        if (config.fairPlayMode()) {
            return layer.kind() == MapLayer.Kind.SURFACE;
        }
        if (layer.kind() == MapLayer.Kind.SURFACE) {
            return !MapLayerPolicy.NETHER.equals(current.dimensionId);
        }
        if (MapLayerPolicy.NETHER.equals(current.dimensionId)) {
            return true;
        }
        return MapLayerPolicy.OVERWORLD.equals(current.dimensionId)
                && current.layer.kind() == MapLayer.Kind.CAVE;
    }

    private boolean acceptsTileKey(
            DimensionRuntime current,
            ProfileState currentProfile,
            MapTileKey key
    ) {
        return current != null
                && currentProfile != null
                && lifecycle.matches(current.generation)
                && key.profileId().equals(currentProfile.identity.profileId())
                && (!currentProfile.config.fairPlayMode() || key.layer().kind() == MapLayer.Kind.SURFACE);
    }

    private boolean matchesActiveWorld(DimensionRuntime current, ClientWorld world) {
        return current != null
                && world == client.world
                && current.dimensionId.equals(dimensionId(world))
                && lifecycle.matches(current.generation);
    }

    private void trackCaveLayer(DimensionRuntime current, ChunkPos chunk, MapLayer layer) {
        if (layer.kind() == MapLayer.Kind.CAVE) {
            current.caveLayers.touch(chunk, layer, current.layer);
        }
    }

    private void resetVolatileState(boolean currentlyDead) {
        dirtyChunks = new DirtyChunkQueue(DIRTY_CHUNK_CAPACITY);
        radarTracker.clear();
        radarSnapshot = List.of();
        deathEdges.reset(currentlyDead);
        capturedSnapshots = 0L;
        unavailableSnapshots = 0L;
        tick = 0L;
        presentationActive = true;
        if (runtime != null && profile != null && client.player != null) {
            try {
                restartLoadedChunkSweep(client.player);
            } catch (RuntimeException failure) {
                loadedChunkSweep = null;
                diagnostics.record(SessionErrorCode.DIRTY_SIGNAL_FAILED);
            }
            if (client.world != null) {
                try {
                    for (Entity entity : client.world.getEntities()) {
                        try {
                            radarTracker.onEntityLoaded(entity);
                        } catch (RuntimeException failure) {
                            diagnostics.record(SessionErrorCode.SNAPSHOT_FAILED);
                        }
                    }
                } catch (RuntimeException failure) {
                    diagnostics.record(SessionErrorCode.SNAPSHOT_FAILED);
                }
            }
            try {
                enqueueLoadedChunk(runtime, profile, client.player.getChunkPos());
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.DIRTY_SIGNAL_FAILED);
            }
        } else {
            loadedChunkSweep = null;
        }
    }

    static boolean observeDeathBeforeVolatileReset(DeathEdgeTracker tracker, boolean currentlyDead) {
        return Objects.requireNonNull(tracker, "tracker").update(currentlyDead);
    }

    private void closeRuntime() {
        DimensionRuntime closing = runtime;
        runtime = null;
        dirtyChunks.clear();
        loadedChunkSweep = null;
        radarTracker.clear();
        radarSnapshot = List.of();
        deathEdges.clear();
        if (closing != null) {
            try {
                closing.close();
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.PIPELINE_FAILED);
            }
        }
    }

    private void disconnectInternal() {
        invalidateProfileAction();
        closeRuntime();
        ProfileState closingProfile = profile;
        profile = null;
        scope = null;
        if (closingProfile != null) {
            try {
                appendDrain(closingProfile.closeAndDrain());
            } catch (RuntimeException failure) {
                diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
            }
        }
        lifecycle.close();
        resetVolatileState(false);
    }

    private void appendDrain(CompletableFuture<Void> drain) {
        Objects.requireNonNull(drain, "drain");
        CompletableFuture<Void> previous = pendingDrain;
        pendingDrain = previous.isDone() ? drain : CompletableFuture.allOf(previous, drain);
    }

    private void advanceStateRevision(boolean waypointChanged) {
        stateRevision = nextRevision(stateRevision);
        if (waypointChanged) {
            waypointRevision = nextRevision(waypointRevision);
        }
    }

    private static long nextRevision(long current) {
        return current == Long.MAX_VALUE ? 0L : current + 1L;
    }

    private ScopeState requireWritableCatalog() {
        ScopeState current = requireScopeState();
        if (current.catalogRepairPending) {
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
            throw new IllegalStateException("Profile catalog recovery repair is pending");
        }
        return current;
    }

    private ScopeState requireScopeState() {
        ScopeState current = scope;
        if (current == null || lifecycle.state() != SessionLifecycle.State.OPEN) {
            throw new IllegalStateException("No map player scope is open");
        }
        return current;
    }

    private ProfileState requireProfileState() {
        ProfileState current = profile;
        if (current == null || lifecycle.state() != SessionLifecycle.State.OPEN) {
            throw new IllegalStateException("No map profile is open");
        }
        return current;
    }

    private ClientWorld requireWorld() {
        ClientWorld world = client.world;
        if (world == null) {
            throw new IllegalStateException("An active client world is required");
        }
        return world;
    }

    private ClientPlayerEntity requirePlayer() {
        ClientPlayerEntity player = client.player;
        if (player == null) {
            throw new IllegalStateException("An active client player is required");
        }
        return player;
    }

    private void requireClientThread() {
        if (!client.isOnThread()) {
            throw new IllegalStateException("Map client session access must run on the Minecraft client thread");
        }
    }

    private static String dimensionId(ClientWorld world) {
        return world.getRegistryKey().getValue().toString();
    }

    private static boolean storeExists(MapConfigStore store) {
        return Files.exists(store.file()) || Files.exists(store.file().resolveSibling(
                store.file().getFileName() + ".bak"
        ));
    }

    private static boolean recoveryPending(ScopeState scope, ProfileState profile) {
        return (scope != null && (scope.catalogRepairPending || scope.serverConfigRepairPending))
                || (profile != null && (profile.configRepairPending
                || profile.waypointRepairPending
                || profile.mutationGate.durableConfigTransactionPending()));
    }

    private static final class ScopeState {
        private final InstallationSalt salt;
        private final PlayerScopeIdentity playerScope;
        private final ProfileCatalogStore catalogStore;
        private ProfileCatalogService catalog;
        private final boolean catalogRepairPending;
        private final MapConfigStore serverConfigStore;
        private final boolean serverConfigRepairPending;
        private MapConfig serverConfig;
        private boolean serverConfigInitialized;
        private ProfileCatalog catalogSnapshot;

        private ScopeState(
                InstallationSalt salt,
                PlayerScopeIdentity playerScope,
                ProfileCatalogStore catalogStore,
                ProfileCatalogService catalog,
                boolean catalogRepairPending,
                MapConfigStore serverConfigStore,
                MapConfig serverConfig,
                boolean serverConfigInitialized,
                boolean serverConfigRepairPending
        ) {
            this.salt = Objects.requireNonNull(salt, "salt");
            this.playerScope = Objects.requireNonNull(playerScope, "playerScope");
            this.catalogStore = Objects.requireNonNull(catalogStore, "catalogStore");
            this.catalog = Objects.requireNonNull(catalog, "catalog");
            this.catalogSnapshot = catalog.snapshot();
            this.catalogRepairPending = catalogRepairPending;
            this.serverConfigStore = Objects.requireNonNull(serverConfigStore, "serverConfigStore");
            this.serverConfig = Objects.requireNonNull(serverConfig, "serverConfig");
            this.serverConfigInitialized = serverConfigInitialized;
            this.serverConfigRepairPending = serverConfigRepairPending;
        }

        private ScopeState detached(ProfileCatalog catalogSnapshot) {
            return new ScopeState(
                    salt,
                    playerScope,
                    catalogStore,
                    new ProfileCatalogService(catalogSnapshot),
                    catalogRepairPending,
                    serverConfigStore,
                    serverConfig,
                    serverConfigInitialized,
                    serverConfigRepairPending
            );
        }
    }

    private static final class ConfigPreparationState {
        private final MapConfigStore globalConfigStore;
        private final boolean globalConfigRepairPending;
        private MapConfig globalConfig;
        private boolean globalConfigInitialized;

        private ConfigPreparationState(
                MapConfigStore globalConfigStore,
                MapConfig globalConfig,
                boolean globalConfigInitialized,
                boolean globalConfigRepairPending
        ) {
            this.globalConfigStore = Objects.requireNonNull(globalConfigStore, "globalConfigStore");
            this.globalConfig = Objects.requireNonNull(globalConfig, "globalConfig");
            this.globalConfigInitialized = globalConfigInitialized;
            this.globalConfigRepairPending = globalConfigRepairPending;
        }
    }

    /** Opaque result of background preparation; it can be committed at most once. */
    public static final class PreparedOpen {
        private final ConfigPreparationState configState;
        private final ScopeState scope;
        private final PreparedProfile profile;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private PreparedOpen(
                ConfigPreparationState configState,
                ScopeState scope,
                PreparedProfile profile
        ) {
            this.configState = Objects.requireNonNull(configState, "configState");
            this.scope = Objects.requireNonNull(scope, "scope");
            this.profile = Objects.requireNonNull(profile, "profile");
        }

        private void claim() {
            if (!claimed.compareAndSet(false, true)) {
                throw new IllegalStateException("Prepared map session has already been committed");
            }
        }
    }

    private static final class ActiveProfileAction {
        private final ProfileActionReceipt<ProfileCatalogEntry> receipt;
        private final ScopeState expectedScope;
        private final ProfileState expectedProfile;
        private final long expectedGeneration;
        private final ProfileCatalog candidateCatalog;
        private final ProfileCatalogService candidateCatalogService;
        private final ProfileCatalogEntry result;
        private final String targetProfileId;
        private CompletableFuture<PreparedProfile> preparation;
        private ConfigPreparationState configState;
        private PreparedProfile preparedProfile;
        private ProfileState stagedProfile;
        private DimensionRuntime stagedRuntime;
        private long stagedGeneration;
        private MapConfig preparedGlobalConfig;
        private MapConfig preparedServerConfig;

        private ActiveProfileAction(
                ProfileActionReceipt<ProfileCatalogEntry> receipt,
                ScopeState expectedScope,
                ProfileState expectedProfile,
                long expectedGeneration,
                ProfileCatalog candidateCatalog,
                ProfileCatalogEntry result,
                String targetProfileId
        ) {
            this.receipt = Objects.requireNonNull(receipt, "receipt");
            this.expectedScope = Objects.requireNonNull(expectedScope, "expectedScope");
            this.expectedProfile = Objects.requireNonNull(expectedProfile, "expectedProfile");
            this.expectedGeneration = expectedGeneration;
            this.candidateCatalog = Objects.requireNonNull(candidateCatalog, "candidateCatalog");
            this.candidateCatalogService = new ProfileCatalogService(candidateCatalog);
            this.result = Objects.requireNonNull(result, "result");
            this.targetProfileId = targetProfileId;
        }
    }

    private record PreparedProfile(
            String manualProfileId,
            ProfileIdentity identity,
            Path tileRoot,
            MapConfigStore configStore,
            MapConfigStore globalConfigStore,
            MapConfigStore serverConfigStore,
            ScopedConfigTransactionStore configTransactionStore,
            WaypointStore waypointStore,
            MapConfig config,
            WaypointService waypoints,
            boolean configRepairPending,
            boolean waypointRepairPending,
            boolean configScopeNormalizationNeeded,
            boolean durableConfigTransactionPending
    ) {
        private ProfileState startWriter(
                MinecraftClient client,
                ProfileCatalogStore catalogStore,
                ProfileStoreWriteCoordinator profileStoreWrites,
                SessionDiagnostics diagnostics
        ) {
            MapTileRepository repository = new MapTileRepository(
                    new TileStore(tileRoot, new TileCodec()),
                    config.activeCacheBytes(),
                    config.diskCacheBytes(),
                    failure -> diagnostics.record(failure instanceof UnsupportedDataVersionException
                            ? SessionErrorCode.TILE_SCHEMA_UNSUPPORTED
                            : SessionErrorCode.TILE_IO_FAILED)
            );
            try {
                CoalescingProfileWriter writer = new CoalescingProfileWriter(
                        configStore,
                        globalConfigStore,
                        serverConfigStore,
                        configTransactionStore,
                        waypointStore,
                        catalogStore,
                        profileStoreWrites,
                        diagnostics
                );
                return new ProfileState(
                        manualProfileId,
                        identity,
                        config,
                        waypoints,
                        configRepairPending,
                        waypointRepairPending,
                        new ClientChunkSnapshotter(client),
                        repository,
                        writer,
                        new ProfileMutationGate(durableConfigTransactionPending)
                );
            } catch (RuntimeException failure) {
                repository.close();
                throw failure;
            }
        }
    }

    private static final class ProfileState implements AutoCloseable {
        private final String manualProfileId;
        private final ProfileIdentity identity;
        private WaypointService waypoints;
        private WaypointData waypointSnapshot;
        private final WaypointMutationGate waypointMutations = new WaypointMutationGate();
        private final QueuedDeathSlot queuedDeaths = new QueuedDeathSlot();
        private AutomaticWaypointMutation automaticWaypointMutation;
        private final boolean configRepairPending;
        private final boolean waypointRepairPending;
        private final ClientChunkSnapshotter snapshotter;
        private final CoalescingProfileWriter writer;
        private final MapTileRepository repository;
        private final ProfileMutationGate mutationGate;
        private MapConfig config;

        private ProfileState(
                String manualProfileId,
                ProfileIdentity identity,
                MapConfig config,
                WaypointService waypoints,
                boolean configRepairPending,
                boolean waypointRepairPending,
                ClientChunkSnapshotter snapshotter,
                MapTileRepository repository,
                CoalescingProfileWriter writer,
                ProfileMutationGate mutationGate
        ) {
            this.manualProfileId = manualProfileId;
            this.identity = identity;
            this.config = config;
            this.waypoints = waypoints;
            this.waypointSnapshot = waypoints.snapshot();
            this.configRepairPending = configRepairPending;
            this.waypointRepairPending = waypointRepairPending;
            this.snapshotter = snapshotter;
            this.repository = repository;
            this.writer = writer;
            this.mutationGate = mutationGate;
        }

        private CompletableFuture<Void> closeAndDrain() {
            writer.close();
            repository.close();
            return CompletableFuture.allOf(writer.whenDrained(), repository.whenDrained());
        }

        @Override
        public void close() {
            closeAndDrain();
        }
    }

    /** Client-thread single-flight gate that keeps failed mutations locked until rollback finishes. */
    static final class WaypointMutationGate {
        private Phase phase = Phase.IDLE;

        boolean tryBegin(boolean writerIdle, boolean profileActionPending) {
            if (!writerIdle || profileActionPending || phase != Phase.IDLE) {
                return false;
            }
            phase = Phase.WRITING;
            return true;
        }

        void complete(CoalescingProfileWriter.WaypointPersistence persistence) {
            if (phase != Phase.WRITING) {
                return;
            }
            phase = persistence == CoalescingProfileWriter.WaypointPersistence.COMMITTED
                    ? Phase.IDLE
                    : Phase.ROLLBACK_REQUIRED;
        }

        void rollbackComplete() {
            if (phase != Phase.ROLLBACK_REQUIRED) {
                throw new IllegalStateException("No waypoint rollback is pending");
            }
            phase = Phase.IDLE;
        }

        void cancel() {
            phase = Phase.IDLE;
        }

        boolean pending() {
            return phase != Phase.IDLE;
        }

        boolean rollbackRequired() {
            return phase == Phase.ROLLBACK_REQUIRED;
        }

        private enum Phase {
            IDLE,
            WRITING,
            ROLLBACK_REQUIRED
        }
    }

    /** One-entry client-thread queue; every offer replaces the older unpersisted death point. */
    static final class QueuedDeathSlot {
        private static final int MAX_RETRY_DELAY_TICKS = 128;

        private DeathPoint latest;
        private DeathPoint attempted;
        private int consecutiveFailures;
        private int retryDelayTicks;

        void offer(DeathPoint death) {
            DeathPoint offered = Objects.requireNonNull(death, "death");
            if (!offered.equals(latest)) {
                consecutiveFailures = 0;
                retryDelayTicks = 0;
            }
            latest = offered;
        }

        Optional<DeathPoint> beginAttempt() {
            if (attempted != null || latest == null) {
                return Optional.empty();
            }
            if (retryDelayTicks > 0) {
                retryDelayTicks--;
                return Optional.empty();
            }
            attempted = latest;
            return Optional.of(attempted);
        }

        boolean isEmpty() {
            return latest == null;
        }

        /**
         * Moves this profile's newest unpersisted death into a successfully committed profile.
         * The destination's queued and already-persisted values win ties and later timestamps, so
         * a stale source retry can never overwrite a newer death already owned by the destination.
         * The source is always cleared after handoff because its writer is about to close.
         */
        void handoffLatestTo(QueuedDeathSlot destination, Optional<DeathPoint> destinationPersisted) {
            QueuedDeathSlot target = Objects.requireNonNull(destination, "destination");
            Optional<DeathPoint> persisted = Objects.requireNonNull(
                    destinationPersisted,
                    "destinationPersisted"
            );
            if (target == this || latest == null) {
                return;
            }
            DeathPoint candidate = latest;
            long newestDestinationTimestamp = persisted
                    .map(DeathPoint::diedAtEpochMillis)
                    .orElse(Long.MIN_VALUE);
            if (target.latest != null) {
                newestDestinationTimestamp = Math.max(
                        newestDestinationTimestamp,
                        target.latest.diedAtEpochMillis()
                );
            }
            if (candidate.diedAtEpochMillis() > newestDestinationTimestamp) {
                target.offer(candidate);
            }
            latest = null;
            attempted = null;
            consecutiveFailures = 0;
            retryDelayTicks = 0;
        }

        void completeAttempt(DeathPoint expected, boolean committed) {
            Objects.requireNonNull(expected, "expected");
            if (!expected.equals(attempted)) {
                throw new IllegalStateException("Death-point attempt ownership changed");
            }
            if (committed && expected.equals(latest)) {
                latest = null;
                consecutiveFailures = 0;
                retryDelayTicks = 0;
            } else if (!committed && expected.equals(latest)) {
                consecutiveFailures = Math.min(consecutiveFailures + 1, 9);
                retryDelayTicks = consecutiveFailures <= 1
                        ? 0
                        : Math.min(MAX_RETRY_DELAY_TICKS, 1 << (consecutiveFailures - 2));
            } else {
                // A newer death owns the slot and should not inherit the older attempt's backoff.
                consecutiveFailures = 0;
                retryDelayTicks = 0;
            }
            attempted = null;
        }
    }

    private record AutomaticWaypointMutation(DeathPoint death, WaypointUpdate update) {
        private AutomaticWaypointMutation {
            Objects.requireNonNull(death, "death");
            Objects.requireNonNull(update, "update");
        }
    }

    private static final class DimensionRuntime implements AutoCloseable {
        private final long generation;
        private final String dimensionId;
        private final MapTileRepository repository;
        private final MapPipeline pipeline;
        private final CaveLayerRegistry caveLayers = new CaveLayerRegistry();
        private final AutomaticCaveDetector automaticCaveDetector = new AutomaticCaveDetector();
        private final AtomicBoolean active = new AtomicBoolean(true);
        private MapLayer layer;

        private DimensionRuntime(
                long generation,
                String dimensionId,
                MapLayer layer,
                MapTileRepository repository,
                MapPipeline pipeline
        ) {
            this.generation = generation;
            this.dimensionId = dimensionId;
            this.layer = layer;
            this.repository = repository;
            this.pipeline = pipeline;
        }

        private boolean isActive(long expectedGeneration) {
            return active.get() && generation == expectedGeneration;
        }

        @Override
        public void close() {
            if (!active.compareAndSet(true, false)) {
                return;
            }
            caveLayers.clear();
            pipeline.close();
        }
    }

    private static final class CaveLayerRegistry {
        private final LinkedHashMap<Long, CaveLayerUsage> usage = new LinkedHashMap<>(16, 0.75F, true);

        void touch(ChunkPos chunk, MapLayer layer, MapLayer currentView) {
            long key = chunk.toLong();
            CaveLayerUsage layers = usage.get(key);
            if (layers == null) {
                if (usage.size() >= MAX_TRACKED_CAVE_CHUNKS) {
                    Iterator<Long> oldest = usage.keySet().iterator();
                    if (oldest.hasNext()) {
                        oldest.next();
                        oldest.remove();
                    }
                }
                layers = new CaveLayerUsage();
                usage.put(key, layers);
            }
            layers.touch(layer, currentView);
        }

        void remove(ChunkPos chunk) {
            usage.remove(chunk.toLong());
        }

        int chunkCount() {
            return usage.size();
        }

        int layerCount() {
            return usage.values().stream().mapToInt(CaveLayerUsage::size).sum();
        }

        boolean contains(ChunkPos chunk, int layerIndex) {
            CaveLayerUsage layers = usage.get(chunk.toLong());
            return layers != null && layers.contains(layerIndex);
        }

        void clear() {
            usage.clear();
        }
    }

    /** Center-out bounded square sweep used after profile/runtime rebuilds and dirty overflow. */
    static final class LoadedChunkSweep {
        record Coordinate(int chunkX, int chunkZ) {
        }

        private final int centerX;
        private final int centerZ;
        private final int total;
        private int index;

        LoadedChunkSweep(int centerX, int centerZ, int radius) {
            if (radius < 0 || radius > 32) {
                throw new IllegalArgumentException("radius must be within 0..32");
            }
            this.centerX = centerX;
            this.centerZ = centerZ;
            int side = radius * 2 + 1;
            this.total = side * side;
        }

        Optional<Coordinate> next() {
            if (finished()) {
                return Optional.empty();
            }
            int ordinal = index++;
            if (ordinal == 0) {
                return Optional.of(new Coordinate(centerX, centerZ));
            }
            int ring = (int) Math.ceil((Math.sqrt(ordinal + 1.0) - 1.0) / 2.0);
            int side = ring * 2;
            int position = ordinal - (side - 1) * (side - 1);
            int offsetX;
            int offsetZ;
            if (position < side) {
                offsetX = ring;
                offsetZ = -ring + 1 + position;
            } else if (position < side * 2) {
                offsetX = ring - 1 - (position - side);
                offsetZ = ring;
            } else if (position < side * 3) {
                offsetX = -ring;
                offsetZ = ring - 1 - (position - side * 2);
            } else {
                offsetX = -ring + 1 + (position - side * 3);
                offsetZ = -ring;
            }
            return Optional.of(new Coordinate(centerX + offsetX, centerZ + offsetZ));
        }

        boolean finished() {
            return index >= total;
        }
    }
}
