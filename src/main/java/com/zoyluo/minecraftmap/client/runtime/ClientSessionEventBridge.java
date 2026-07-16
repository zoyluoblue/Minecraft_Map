package com.zoyluo.minecraftmap.client.runtime;

import com.zoyluo.minecraftmap.capture.MapDirtyBridge;
import com.zoyluo.minecraftmap.profile.RecoveringJsonFile;
import com.zoyluo.minecraftmap.session.MapClientSession;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.network.ClientConnection;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.WorldChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Fabric lifecycle adapter for {@link MapClientSession}.
 *
 * <p>The registered Fabric callbacks live for the Minecraft client process because Fabric's
 * array-backed events do not expose unregister handles. Session-owned workers and the static
 * dirty listener are nevertheless closed on disconnect/client shutdown. Pre-open buffering is
 * bounded and stores only chunk coordinates and integer entity IDs, never world/entity objects.</p>
 */
public final class ClientSessionEventBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("minecraft_map/session_events");
    private static final int MAX_OPEN_RETRY_TICKS = 600;
    private static final int MAX_BUFFERED_CHUNKS = 512;
    private static final int MAX_BUFFERED_ENTITY_IDS = 1_024;
    private static final long SHUTDOWN_DRAIN_TIMEOUT_SECONDS = 5L;
    private static final long ERROR_REPORT_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30L);

    public enum OpenStatus {
        OPENED,
        RECOVERY_REQUIRED,
        FAILED
    }

    public enum RecoveryConfirmation {
        COMPLETED,
        RETRYING,
        NONE,
        FAILED
    }

    public enum PresentationStatus {
        OPEN,
        OPENING,
        RECOVERY_REQUIRED,
        FAILED,
        DISCONNECTED
    }

    /** Persistent, address-free state for screens; unlike OpenOutcome it is not one-shot. */
    public record PresentationState(PresentationStatus status, String stableCode) {
        public PresentationState {
            Objects.requireNonNull(status, "status");
            stableCode = Objects.requireNonNull(stableCode, "stableCode");
            if (stableCode.length() > 96) {
                throw new IllegalArgumentException("stableCode must be at most 96 characters");
            }
        }
    }

    /** One-shot, address-free result consumed through {@link #pollOpenOutcome()}. */
    public record OpenOutcome(
            OpenStatus status,
            String stableCode,
            long generation,
            boolean firstUseWarning
    ) {
        public OpenOutcome {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(stableCode, "stableCode");
            if (stableCode.isBlank() || stableCode.length() > 96) {
                throw new IllegalArgumentException("stableCode must be non-empty and at most 96 characters");
            }
        }
    }

    private enum ErrorCode {
        OPEN_NOT_READY("MMAP_EVENT_OPEN_NOT_READY"),
        OPEN_IO_FAILED("MMAP_EVENT_OPEN_IO_FAILED"),
        OPEN_RUNTIME_FAILED("MMAP_EVENT_OPEN_RUNTIME_FAILED"),
        OPEN_RECOVERY_REQUIRED("MMAP_EVENT_OPEN_RECOVERY_REQUIRED"),
        RECOVERY_REBUILD_FAILED("MMAP_EVENT_RECOVERY_REBUILD_FAILED"),
        JOIN_CALLBACK_FAILED("MMAP_EVENT_JOIN_CALLBACK_FAILED"),
        WORLD_CHANGE_CALLBACK_FAILED("MMAP_EVENT_WORLD_CHANGE_CALLBACK_FAILED"),
        CHUNK_LOAD_CALLBACK_FAILED("MMAP_EVENT_CHUNK_LOAD_CALLBACK_FAILED"),
        CHUNK_UNLOAD_CALLBACK_FAILED("MMAP_EVENT_CHUNK_UNLOAD_CALLBACK_FAILED"),
        ENTITY_LOAD_CALLBACK_FAILED("MMAP_EVENT_ENTITY_LOAD_CALLBACK_FAILED"),
        ENTITY_UNLOAD_CALLBACK_FAILED("MMAP_EVENT_ENTITY_UNLOAD_CALLBACK_FAILED"),
        DIRTY_CALLBACK_FAILED("MMAP_EVENT_DIRTY_CALLBACK_FAILED"),
        TICK_CALLBACK_FAILED("MMAP_EVENT_TICK_CALLBACK_FAILED"),
        DISCONNECT_CALLBACK_FAILED("MMAP_EVENT_DISCONNECT_CALLBACK_FAILED"),
        SHUTDOWN_CALLBACK_FAILED("MMAP_EVENT_SHUTDOWN_CALLBACK_FAILED"),
        SHUTDOWN_DRAIN_TIMEOUT("MMAP_EVENT_SHUTDOWN_DRAIN_TIMEOUT"),
        PREOPEN_CHUNK_OVERFLOW("MMAP_EVENT_PREOPEN_CHUNK_OVERFLOW"),
        PREOPEN_ENTITY_OVERFLOW("MMAP_EVENT_PREOPEN_ENTITY_OVERFLOW");

        private final String stableCode;

        ErrorCode(String stableCode) {
            this.stableCode = stableCode;
        }
    }

    private record IdentityInput(String value, boolean multiplayer) {
        private IdentityInput {
            Objects.requireNonNull(value, "value");
            if (value.isBlank()) {
                throw new IllegalArgumentException("Server identity input cannot be blank");
            }
        }
    }

    private final MinecraftClient client;
    private final MapClientSession session;
    private final Consumer<String> errorReporter;
    private final EnumMap<ErrorCode, Long> lastErrorReportNanos = new EnumMap<>(ErrorCode.class);
    private final AtomicReference<OpenOutcome> openOutcome = new AtomicReference<>();
    private volatile OpenOutcome latestOpenOutcome;
    private final LinkedHashSet<Long> bufferedChunkPositions = new LinkedHashSet<>();
    private final LinkedHashSet<Integer> bufferedEntityIds = new LinkedHashSet<>();

    private boolean registered;
    private volatile boolean stopped;
    private volatile boolean openPending;
    private RecoveringJsonFile.RecoveryRequest pendingRecovery;
    private int openRetryTicksRemaining;
    private boolean dirtyListenerActive;
    private CompletableFuture<MapClientSession.PreparedOpen> openPreparation;
    private final OpenPreparationGate openPreparationGate = new OpenPreparationGate();

    public ClientSessionEventBridge(MinecraftClient client, Path dataRoot) {
        this(client, dataRoot, stableCode -> LOGGER.warn(stableCode));
    }

    public ClientSessionEventBridge(
            MinecraftClient client,
            Path dataRoot,
            Consumer<String> errorReporter
    ) {
        this.client = Objects.requireNonNull(client, "client");
        this.session = new MapClientSession(client, Objects.requireNonNull(dataRoot, "dataRoot"));
        this.errorReporter = Objects.requireNonNull(errorReporter, "errorReporter");
    }

    /** Registers all callbacks once. Fabric does not support unregistering these listeners. */
    public synchronized ClientSessionEventBridge register() {
        if (registered) {
            return this;
        }
        if (stopped) {
            throw new IllegalStateException("A stopped client session bridge cannot be registered");
        }
        registered = true;
        ClientPlayConnectionEvents.JOIN.register((handler, sender, eventClient) -> handleJoin(eventClient));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, eventClient) -> handleDisconnect(eventClient));
        ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register(this::handleWorldChange);
        ClientChunkEvents.CHUNK_LOAD.register(this::handleChunkLoad);
        ClientChunkEvents.CHUNK_UNLOAD.register(this::handleChunkUnload);
        ClientEntityEvents.ENTITY_LOAD.register(this::handleEntityLoad);
        ClientEntityEvents.ENTITY_UNLOAD.register(this::handleEntityUnload);
        ClientTickEvents.END_CLIENT_TICK.register(this::handleEndTick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(this::handleClientStopping);
        return this;
    }

    public MapClientSession session() {
        return session;
    }

    public boolean openPending() {
        return openPending;
    }

    /** Returns an open result once and atomically clears it. */
    public Optional<OpenOutcome> pollOpenOutcome() {
        return Optional.ofNullable(openOutcome.getAndSet(null));
    }

    public boolean hasPendingRecovery() {
        return pendingRecovery != null;
    }

    public PresentationState presentationState() {
        if (pendingRecovery != null) {
            return new PresentationState(PresentationStatus.RECOVERY_REQUIRED,
                    ErrorCode.OPEN_RECOVERY_REQUIRED.stableCode);
        }
        if (session.isOpen()) {
            return new PresentationState(PresentationStatus.OPEN, "");
        }
        if (openPending) {
            return new PresentationState(PresentationStatus.OPENING, "");
        }
        OpenOutcome latest = latestOpenOutcome;
        if (latest != null && latest.status() == OpenStatus.FAILED) {
            return new PresentationState(PresentationStatus.FAILED, latest.stableCode());
        }
        return new PresentationState(PresentationStatus.DISCONNECTED, "");
    }

    /** Re-arms the bounded open loop after a player explicitly presses Retry. */
    public boolean retryOpen() {
        if (!client.isOnThread()) {
            throw new IllegalStateException("Session retry must run on the client thread");
        }
        if (stopped || pendingRecovery != null || client.world == null || client.player == null) {
            return false;
        }
        invalidateOpenPreparation();
        if (session.isOpen()) {
            closeActiveSession();
        }
        clearOpenOutcome();
        openPending = true;
        openRetryTicksRemaining = MAX_OPEN_RETRY_TICKS;
        activateDirtyListener();
        attemptOpen();
        return true;
    }

    /** Routes a recovery gate discovered while switching an inactive profile into the same UI flow. */
    public void presentRecovery(RecoveringJsonFile.RecoveryRequest request) {
        if (!client.isOnThread()) {
            throw new IllegalStateException("Recovery presentation must run on the client thread");
        }
        if (stopped) {
            throw new IllegalStateException("A stopped client session cannot present recovery");
        }
        closeActiveSession();
        requireRecovery(request);
    }

    /** Preserves the corrupt copies, then retries the regular open path after explicit UI confirmation. */
    public RecoveryConfirmation confirmRecovery() {
        if (!client.isOnThread()) {
            throw new IllegalStateException("Recovery confirmation must run on the client thread");
        }
        RecoveringJsonFile.RecoveryRequest request = pendingRecovery;
        if (request == null || stopped) {
            return RecoveryConfirmation.NONE;
        }
        try {
            request.confirmRebuild();
            pendingRecovery = null;
            clearOpenOutcome();
            invalidateOpenPreparation();
            openPending = true;
            openRetryTicksRemaining = MAX_OPEN_RETRY_TICKS;
            activateDirtyListener();
            return attemptOpen() ? RecoveryConfirmation.COMPLETED : RecoveryConfirmation.RETRYING;
        } catch (IOException failure) {
            report(ErrorCode.RECOVERY_REBUILD_FAILED);
            return RecoveryConfirmation.FAILED;
        }
    }

    private void handleJoin(MinecraftClient eventClient) {
        if (!accepts(eventClient)) {
            return;
        }
        try {
            invalidateOpenPreparation();
            closeActiveSession();
            bufferedChunkPositions.clear();
            bufferedEntityIds.clear();
            clearOpenOutcome();
            pendingRecovery = null;
            openPending = true;
            openRetryTicksRemaining = MAX_OPEN_RETRY_TICKS;
            activateDirtyListener();
            attemptOpen();
        } catch (RuntimeException failure) {
            failOpen(ErrorCode.JOIN_CALLBACK_FAILED);
        }
    }

    private void handleWorldChange(MinecraftClient eventClient, ClientWorld world) {
        if (!accepts(eventClient)) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.onWorldChanged(world);
            } else if (openPending) {
                // Primitive IDs and coordinates belong to the previous world instance.
                bufferedChunkPositions.clear();
                bufferedEntityIds.clear();
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.WORLD_CHANGE_CALLBACK_FAILED);
        }
    }

    private void handleChunkLoad(ClientWorld world, WorldChunk chunk) {
        if (stopped) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.onChunkLoaded(world, chunk);
            } else if (openPending && world == client.world) {
                addBufferedChunk(chunk.getPos().toLong());
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.CHUNK_LOAD_CALLBACK_FAILED);
        }
    }

    private void handleChunkUnload(ClientWorld world, WorldChunk chunk) {
        if (stopped) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.onChunkUnloaded(world, chunk);
            } else {
                bufferedChunkPositions.remove(chunk.getPos().toLong());
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.CHUNK_UNLOAD_CALLBACK_FAILED);
        }
    }

    private void handleEntityLoad(Entity entity, ClientWorld world) {
        if (stopped) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.onEntityLoaded(entity);
            } else if (openPending && world == client.world) {
                addBufferedEntity(entity.getId());
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.ENTITY_LOAD_CALLBACK_FAILED);
        }
    }

    private void handleEntityUnload(Entity entity, ClientWorld world) {
        if (stopped) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.onEntityUnloaded(entity);
            } else {
                bufferedEntityIds.remove(entity.getId());
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.ENTITY_UNLOAD_CALLBACK_FAILED);
        }
    }

    private void handleBlockDirty(ClientWorld world, BlockPos position) {
        if (stopped) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.onBlockDirty(world, position);
            } else if (openPending && world == client.world) {
                addBufferedChunk(ChunkPos.toLong(position));
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.DIRTY_CALLBACK_FAILED);
        }
    }

    private void handleEndTick(MinecraftClient eventClient) {
        if (!accepts(eventClient)) {
            return;
        }
        try {
            if (openPending) {
                attemptOpen();
                if (!openPending) {
                    // A permanent I/O/runtime failure already published its one-shot outcome.
                    return;
                }
                if (openPreparation != null) {
                    // Preparation owns blocking I/O on its daemon worker; a slow disk does not
                    // consume the bounded client-state readiness retry budget.
                    return;
                }
                openRetryTicksRemaining--;
                if (openRetryTicksRemaining <= 0) {
                    failOpen(ErrorCode.OPEN_NOT_READY);
                }
                return;
            }
            if (session.isOpen()) {
                session.tick();
            }
        } catch (RuntimeException failure) {
            report(ErrorCode.TICK_CALLBACK_FAILED);
        }
    }

    private void handleDisconnect(MinecraftClient eventClient) {
        if (eventClient != client || stopped) {
            return;
        }
        if (!eventClient.isOnThread()) {
            // Fabric may publish DISCONNECT from the Netty event loop. Session shutdown mutates
            // client-owned state and must therefore be serialized back onto the render thread.
            eventClient.execute(() -> handleDisconnect(eventClient));
            return;
        }
        try {
            invalidateOpenPreparation();
            openPending = false;
            openRetryTicksRemaining = 0;
            clearOpenOutcome();
            pendingRecovery = null;
            bufferedChunkPositions.clear();
            bufferedEntityIds.clear();
            deactivateDirtyListener();
            closeActiveSession();
        } catch (RuntimeException failure) {
            report(ErrorCode.DISCONNECT_CALLBACK_FAILED);
        }
    }

    private void handleClientStopping(MinecraftClient eventClient) {
        if (eventClient != client || stopped) {
            return;
        }
        stopped = true;
        invalidateOpenPreparation();
        openPending = false;
        openRetryTicksRemaining = 0;
        bufferedChunkPositions.clear();
        bufferedEntityIds.clear();
        pendingRecovery = null;
        try {
            long shutdownDeadline = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(SHUTDOWN_DRAIN_TIMEOUT_SECONDS);
            deactivateDirtyListener();
            boolean shutdownFailed = false;
            try {
                session.close();
            } catch (RuntimeException failure) {
                shutdownFailed = true;
                report(ErrorCode.SHUTDOWN_CALLBACK_FAILED);
            }
            try {
                // Always interrupt the preparation worker, even if runtime/profile cleanup above
                // reported an unrelated failure.
                session.shutdownPreparations();
            } catch (RuntimeException failure) {
                shutdownFailed = true;
                report(ErrorCode.SHUTDOWN_CALLBACK_FAILED);
            }
            boolean writesDrained = session.awaitPendingWrites(
                    remainingShutdownNanos(shutdownDeadline),
                    TimeUnit.NANOSECONDS
            );
            boolean preparationStopped = session.awaitPreparationShutdown(
                    remainingShutdownNanos(shutdownDeadline),
                    TimeUnit.NANOSECONDS
            );
            if (shutdownFailed || !writesDrained || !preparationStopped) {
                report(ErrorCode.SHUTDOWN_DRAIN_TIMEOUT);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            report(ErrorCode.SHUTDOWN_DRAIN_TIMEOUT);
        } catch (RuntimeException failure) {
            report(ErrorCode.SHUTDOWN_CALLBACK_FAILED);
        } finally {
            // Ensure a static Mixin facade never retains this bridge after client shutdown.
            if (dirtyListenerActive) {
                MapDirtyBridge.clearListener();
                dirtyListenerActive = false;
            }
        }
    }

    /** Starts at most one background preparation; committing its result is always client-thread work. */
    private boolean attemptOpen() {
        if (!openPending || stopped || client.world == null || client.player == null) {
            return false;
        }
        if (openPreparationGate.active()) {
            return false;
        }
        if (!session.isReadyToOpen()) {
            return false;
        }
        Optional<IdentityInput> identity = resolveIdentity();
        if (identity.isEmpty()) {
            return false;
        }
        IdentityInput input = identity.orElseThrow();
        UUID playerUuid = client.player.getUuid();
        long token = openPreparationGate.tryBegin().orElseThrow();
        CompletableFuture<MapClientSession.PreparedOpen> preparation;
        try {
            preparation = session.prepareOpen(input.value(), playerUuid, null);
        } catch (RuntimeException failure) {
            failOpen(ErrorCode.OPEN_RUNTIME_FAILED);
            return false;
        }
        openPreparation = preparation;
        preparation.whenComplete((prepared, failure) -> client.execute(() ->
                finishOpenPreparation(token, playerUuid, input.multiplayer(), prepared, failure)
        ));
        return false;
    }

    private void finishOpenPreparation(
            long token,
            UUID playerUuid,
            boolean multiplayer,
            MapClientSession.PreparedOpen prepared,
            Throwable failure
    ) {
        if (!openPreparationGate.complete(token)
                || openPreparation == null
                || stopped
                || !openPending) {
            return;
        }
        openPreparation = null;
        if (client.world == null || client.player == null || !client.player.getUuid().equals(playerUuid)) {
            return;
        }
        if (failure != null) {
            Throwable cause = unwrapCompletionFailure(failure);
            if (cause instanceof RecoveringJsonFile.RecoveryRequiredException recovery) {
                requireRecovery(recovery.recoveryRequest());
            } else if (cause instanceof IOException) {
                failOpen(ErrorCode.OPEN_IO_FAILED);
            } else {
                failOpen(ErrorCode.OPEN_RUNTIME_FAILED);
            }
            return;
        }
        try {
            session.commitOpen(prepared);
            pendingRecovery = null;
            openPending = false;
            openRetryTicksRemaining = 0;
            replayBufferedSignals();
            boolean firstUseWarning = multiplayer && !session.config().serverRulesWarningShown();
            String code = session.snapshot().recoveryPending()
                    ? "MMAP_EVENT_OPENED_RECOVERY_PENDING"
                    : "MMAP_EVENT_OPENED";
            publishOpenOutcome(new OpenOutcome(
                    OpenStatus.OPENED,
                    code,
                    session.generation(),
                    firstUseWarning
            ));
        } catch (IOException failureDuringCommit) {
            failOpen(ErrorCode.OPEN_IO_FAILED);
        } catch (RuntimeException failureDuringCommit) {
            failOpen(ErrorCode.OPEN_RUNTIME_FAILED);
        }
    }

    private void invalidateOpenPreparation() {
        openPreparationGate.invalidate();
        CompletableFuture<MapClientSession.PreparedOpen> preparing = openPreparation;
        openPreparation = null;
        if (preparing != null) {
            preparing.cancel(false);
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

    private static long remainingShutdownNanos(long deadline) {
        return Math.max(0L, deadline - System.nanoTime());
    }

    private Optional<IdentityInput> resolveIdentity() {
        ClientPlayNetworkHandler network = client.getNetworkHandler();
        ClientConnection connection = network == null ? null : network.getConnection();
        boolean localConnection = connection != null && connection.isLocal();

        if (client.isInSingleplayer() || localConnection) {
            IntegratedServer integrated = client.getServer();
            if (integrated == null) {
                return Optional.empty();
            }
            Path saveRoot = integrated.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
            Path savesRoot = client.runDirectory.toPath().resolve("saves").toAbsolutePath().normalize();
            String saveIdentity = saveRoot.startsWith(savesRoot)
                    ? savesRoot.relativize(saveRoot).toString()
                    : saveRoot.toString();
            return Optional.of(new IdentityInput("singleplayer-save:" + saveIdentity, false));
        }

        ServerInfo currentServer = client.getCurrentServerEntry();
        if (currentServer != null && currentServer.address != null && !currentServer.address.isBlank()) {
            return Optional.of(new IdentityInput("multiplayer-address:" + currentServer.address, true));
        }
        if (connection != null && connection.getAddress() != null) {
            return Optional.of(new IdentityInput("connection-address:" + connection.getAddress(), true));
        }
        return Optional.empty();
    }

    private void replayBufferedSignals() {
        ClientWorld world = client.world;
        if (world == null || client.player == null || !session.isOpen()) {
            bufferedChunkPositions.clear();
            bufferedEntityIds.clear();
            return;
        }
        int playerY = client.player.getBlockY();
        for (long packed : bufferedChunkPositions) {
            ChunkPos chunk = new ChunkPos(packed);
            session.onBlockDirty(world, chunk.getCenterAtY(playerY));
        }
        bufferedChunkPositions.clear();
        for (int entityId : bufferedEntityIds) {
            Entity entity = world.getEntityById(entityId);
            if (entity != null) {
                session.onEntityLoaded(entity);
            }
        }
        bufferedEntityIds.clear();
    }

    private void addBufferedChunk(long packedPosition) {
        if (bufferedChunkPositions.remove(packedPosition)) {
            bufferedChunkPositions.add(packedPosition);
            return;
        }
        if (bufferedChunkPositions.size() >= MAX_BUFFERED_CHUNKS) {
            removeOldest(bufferedChunkPositions);
            report(ErrorCode.PREOPEN_CHUNK_OVERFLOW);
        }
        bufferedChunkPositions.add(packedPosition);
    }

    private void addBufferedEntity(int entityId) {
        if (bufferedEntityIds.remove(entityId)) {
            bufferedEntityIds.add(entityId);
            return;
        }
        if (bufferedEntityIds.size() >= MAX_BUFFERED_ENTITY_IDS) {
            removeOldest(bufferedEntityIds);
            report(ErrorCode.PREOPEN_ENTITY_OVERFLOW);
        }
        bufferedEntityIds.add(entityId);
    }

    private void failOpen(ErrorCode code) {
        invalidateOpenPreparation();
        openPending = false;
        openRetryTicksRemaining = 0;
        bufferedChunkPositions.clear();
        bufferedEntityIds.clear();
        deactivateDirtyListener();
        if (session.isOpen()) {
            try {
                session.disconnect();
            } catch (RuntimeException ignored) {
                // The stable open failure below is the only player/operator-facing signal.
            }
        }
        report(code);
        publishOpenOutcome(new OpenOutcome(
                OpenStatus.FAILED,
                code.stableCode,
                session.generation(),
                false
        ));
    }

    private void requireRecovery(RecoveringJsonFile.RecoveryRequest request) {
        invalidateOpenPreparation();
        pendingRecovery = Objects.requireNonNull(request, "request");
        openPending = false;
        openRetryTicksRemaining = 0;
        bufferedChunkPositions.clear();
        bufferedEntityIds.clear();
        deactivateDirtyListener();
        report(ErrorCode.OPEN_RECOVERY_REQUIRED);
        publishOpenOutcome(new OpenOutcome(
                OpenStatus.RECOVERY_REQUIRED,
                ErrorCode.OPEN_RECOVERY_REQUIRED.stableCode,
                session.generation(),
                false
        ));
    }

    private void closeActiveSession() {
        if (session.isOpen()) {
            session.disconnect();
        }
    }

    private void activateDirtyListener() {
        MapDirtyBridge.setListener(this::handleBlockDirty);
        dirtyListenerActive = true;
    }

    private void deactivateDirtyListener() {
        if (!dirtyListenerActive) {
            return;
        }
        MapDirtyBridge.clearListener();
        dirtyListenerActive = false;
    }

    private boolean accepts(MinecraftClient eventClient) {
        return !stopped && eventClient == client;
    }

    private void report(ErrorCode code) {
        long now = System.nanoTime();
        synchronized (lastErrorReportNanos) {
            Long last = lastErrorReportNanos.get(code);
            if (last != null && now - last < ERROR_REPORT_INTERVAL_NANOS) {
                return;
            }
            lastErrorReportNanos.put(code, now);
        }
        try {
            errorReporter.accept(code.stableCode);
        } catch (RuntimeException ignored) {
            // Error reporting must never escape a vanilla/Fabric callback.
        }
    }

    private void publishOpenOutcome(OpenOutcome outcome) {
        latestOpenOutcome = Objects.requireNonNull(outcome, "outcome");
        openOutcome.set(outcome);
    }

    private void clearOpenOutcome() {
        latestOpenOutcome = null;
        openOutcome.set(null);
    }

    private static <T> void removeOldest(LinkedHashSet<T> values) {
        Iterator<T> iterator = values.iterator();
        if (iterator.hasNext()) {
            iterator.next();
            iterator.remove();
        }
    }
}
