package com.zoyluo.minecraftmap.pipeline;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.cache.WeightedLruCache;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.persistence.TileStore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/**
 * Bounded asynchronous tile access. Reads are coalesced by key; writes use a
 * dedicated single writer and retain only the newest queued snapshot per tile.
 */
public final class MapTileRepository implements AutoCloseable {
    private static final int MAXIMUM_PENDING_LOADS = 128;
    private static final int MAXIMUM_PENDING_SAVES = 512;
    private static final int MAXIMUM_PENDING_CAVE_SAVES = 64;
    private static final long RENDER_MEMORY_RESERVE_BYTES = 12L * 1024L * 1024L;

    private final StoreOperations store;
    private final WeightedLruCache<MapTileKey, MapTileSnapshot> active;
    private final ThreadPoolExecutor readExecutor;
    private final RepositoryWriteQueue writeQueue;
    private final Thread writer;
    private final CompletableFuture<Void> writerStopped = new CompletableFuture<>();
    private final ConcurrentHashMap<MapTileKey, LoadRequest> inFlightLoads =
            new ConcurrentHashMap<>();
    private final Consumer<IOException> errorHandler;
    /**
     * Serializes the in-memory latest-value view across active-cache publication, queued writes,
     * and asynchronous disk-load completion. Disk I/O is never performed while holding it.
     */
    private final Object tileStateLock = new Object();
    private final Object caveMutationLock = new Object();
    private volatile long maximumDiskBytes;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong saves = new AtomicLong();
    private final AtomicLong loads = new AtomicLong();
    private final AtomicLong recoveries = new AtomicLong();
    private final AtomicLong droppedLoads = new AtomicLong();
    private long nextPublicationId;
    private PublicationLease activePublicationLease;

    public MapTileRepository(
            TileStore store,
            long maximumActiveBytes,
            long maximumDiskBytes,
            Consumer<IOException> errorHandler
    ) {
        this(new TileStoreOperations(Objects.requireNonNull(store, "store")),
                maximumActiveBytes, maximumDiskBytes, errorHandler);
    }

    MapTileRepository(
            StoreOperations store,
            long maximumActiveBytes,
            long maximumDiskBytes,
            Consumer<IOException> errorHandler
    ) {
        this.store = Objects.requireNonNull(store, "store");
        if (maximumActiveBytes < 0L) {
            throw new IllegalArgumentException("maximumActiveBytes cannot be negative");
        }
        this.active = new WeightedLruCache<>(tileCacheBudget(maximumActiveBytes), MapTileSnapshot::estimatedBytes);
        if (maximumDiskBytes < 16L * 1024L * 1024L) {
            throw new IllegalArgumentException("maximumDiskBytes must be at least 16 MiB");
        }
        this.maximumDiskBytes = maximumDiskBytes;
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler");

        ThreadFactory readThreads = runnable -> daemonThread(runnable, "minecraft-map-reader");
        this.readExecutor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAXIMUM_PENDING_LOADS),
                readThreads,
                new ThreadPoolExecutor.AbortPolicy()
        );
        this.writeQueue = new RepositoryWriteQueue(writeQueueBudget(maximumActiveBytes));
        this.writer = daemonThread(this::runWriter, "minecraft-map-writer");
        this.writer.start();
    }

    public MapTileRepository(TileStore store, Consumer<IOException> errorHandler) {
        this(store, MapConstants.DEFAULT_ACTIVE_BYTES, MapConstants.DEFAULT_CACHE_BYTES, errorHandler);
    }

    public MapTileRepository(TileStore store, long maximumActiveBytes, Consumer<IOException> errorHandler) {
        this(store, maximumActiveBytes, MapConstants.DEFAULT_CACHE_BYTES, errorHandler);
    }

    public Optional<MapTileSnapshot> active(MapTileKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (tileStateLock) {
            if (closed.get()) {
                return Optional.empty();
            }
            return newest(active.get(key), writeQueue.latestVisibleTile(key));
        }
    }

    public CompletableFuture<Optional<MapTileSnapshot>> load(MapTileKey key) {
        Objects.requireNonNull(key, "key");
        LoadRequest created;
        synchronized (tileStateLock) {
            if (closed.get()) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            Optional<MapTileSnapshot> cached = newest(active.get(key), writeQueue.latestVisibleTile(key));
            if (cached.isPresent()) {
                return CompletableFuture.completedFuture(cached);
            }
            LoadRequest existing = inFlightLoads.get(key);
            if (existing != null) {
                return existing.completion();
            }
            created = new LoadRequest();
            inFlightLoads.put(key, created);
        }
        try {
            readExecutor.execute(() -> performLoad(key, created));
        } catch (RejectedExecutionException rejected) {
            LoadFinalization finalized = finalizeLoad(key, created, Optional.empty());
            if (!finalized.claimed()) {
                return created.completion();
            }
            if (finalized.failure() != null) {
                created.completion().completeExceptionally(finalized.failure());
            } else if (finalized.resolved().isPresent()) {
                created.completion().complete(finalized.resolved());
            } else {
                droppedLoads.incrementAndGet();
                created.completion().completeExceptionally(rejected);
            }
        }
        return created.completion();
    }

    public List<MapTileSnapshot> publish(MapTileSnapshot tile) {
        return publishInternal(null, tile).evictions();
    }

    PublicationResult publish(PublicationLease lease, MapTileSnapshot tile) {
        Objects.requireNonNull(lease, "lease");
        return publishInternal(lease, tile);
    }

    private PublicationResult publishInternal(PublicationLease lease, MapTileSnapshot tile) {
        Objects.requireNonNull(tile, "tile");
        BooleanSupplier cancelled = lease == null ? () -> false : lease::invalidated;
        while (true) {
            synchronized (tileStateLock) {
                PublicationResult rejected = rejectPublication(lease, tile);
                if (rejected != null) {
                    return rejected;
                }
            }
            if (!writeQueue.awaitTileCapacity(tile, cancelled)) {
                return PublicationResult.invalidated();
            }
            synchronized (tileStateLock) {
                PublicationResult rejected = rejectPublication(lease, tile);
                if (rejected != null) {
                    return rejected;
                }
                if (!writeQueue.offerTileNow(tile)) {
                    continue;
                }
                List<MapTileSnapshot> evictions = active.put(tile.key(), tile);
                observeInFlightPublication(tile, true);
                return PublicationResult.accepted(evictions);
            }
        }
    }

    /**
     * Serializes cave retention metadata, victim clearing, and the new tile through the sole
     * disk writer. The compute worker may wait here; client and render threads never call it.
     */
    public List<MapTileSnapshot> publishCaveChunk(MapTileSnapshot tile, int chunkX, int chunkZ) {
        return publishCaveChunkInternal(null, tile, chunkX, chunkZ).evictions();
    }

    PublicationResult publishCaveChunk(
            PublicationLease lease,
            MapTileSnapshot tile,
            int chunkX,
            int chunkZ
    ) {
        Objects.requireNonNull(lease, "lease");
        return publishCaveChunkInternal(lease, tile, chunkX, chunkZ);
    }

    private PublicationResult publishCaveChunkInternal(
            PublicationLease lease,
            MapTileSnapshot tile,
            int chunkX,
            int chunkZ
    ) {
        Objects.requireNonNull(tile, "tile");
        BooleanSupplier cancelled = lease == null ? () -> false : lease::invalidated;
        CaveWrite write;
        while (true) {
            synchronized (tileStateLock) {
                PublicationResult rejected = rejectPublication(lease, tile);
                if (rejected != null) {
                    return rejected;
                }
            }
            if (!writeQueue.awaitCaveCapacity(tile.estimatedBytes(), cancelled)) {
                return PublicationResult.invalidated();
            }
            synchronized (tileStateLock) {
                PublicationResult rejected = rejectPublication(lease, tile);
                if (rejected != null) {
                    return rejected;
                }
                write = new CaveWrite(tile, chunkX, chunkZ, new CompletableFuture<>());
                if (writeQueue.offerCaveNow(write)) {
                    // Cave data is not visible authority until its retention transaction commits.
                    observeInFlightPublication(tile, false);
                    break;
                }
            }
        }
        try {
            return PublicationResult.accepted(write.completion().join());
        } catch (CompletionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Cave tile write failed", cause);
        }
    }

    private PublicationResult rejectPublication(PublicationLease lease, MapTileSnapshot tile) {
        if (closed.get() || lease != null && !acceptsPublication(lease)) {
            return PublicationResult.invalidated();
        }
        Optional<MapTileSnapshot> current = newest(active.get(tile.key()), writeQueue.latestTile(tile.key()));
        return current.map(existing -> existing.revision() >= tile.revision()).orElse(false)
                ? PublicationResult.superseded()
                : null;
    }

    /** Activates one compute publisher and atomically invalidates its predecessor. */
    PublicationLease openPublicationLease() {
        synchronized (tileStateLock) {
            if (closed.get()) {
                throw new RejectedExecutionException("Tile repository is closed");
            }
            if (nextPublicationId == Long.MAX_VALUE) {
                throw new IllegalStateException("Tile publication generation exhausted");
            }
            if (activePublicationLease != null) {
                activePublicationLease.invalidate();
            }
            PublicationLease opened = new PublicationLease(this, ++nextPublicationId);
            activePublicationLease = opened;
            writeQueue.wakeWaiters();
            return opened;
        }
    }

    private boolean acceptsPublication(PublicationLease lease) {
        return lease.owner == this && activePublicationLease == lease && !lease.invalidated();
    }

    private void closePublication(PublicationLease lease) {
        synchronized (tileStateLock) {
            lease.invalidate();
            if (activePublicationLease == lease) {
                activePublicationLease = null;
            }
            writeQueue.wakeWaiters();
        }
    }

    /** Applies cache budgets without replacing the repository or racing an older disk writer. */
    public void reconfigure(long maximumActiveBytes, long maximumDiskBytes) {
        if (maximumActiveBytes < 0L) {
            throw new IllegalArgumentException("maximumActiveBytes cannot be negative");
        }
        if (maximumDiskBytes < 16L * 1024L * 1024L) {
            throw new IllegalArgumentException("maximumDiskBytes must be at least 16 MiB");
        }
        if (closed.get()) {
            throw new IllegalStateException("Cannot reconfigure a closed tile repository");
        }
        synchronized (tileStateLock) {
            active.setMaximumWeight(tileCacheBudget(maximumActiveBytes));
        }
        writeQueue.setMaximumBytes(writeQueueBudget(maximumActiveBytes));
        this.maximumDiskBytes = maximumDiskBytes;
        writeQueue.offerBudgetEnforcement();
    }

    public int activeTileCount() {
        return active.size();
    }

    public long activeBytes() {
        return active.currentWeight();
    }

    public long activeBudgetBytes() {
        return active.maximumWeight();
    }

    public long queuedSaveBytes() {
        return writeQueue.outstandingBytes();
    }

    public long writeQueueBudgetBytes() {
        return writeQueue.maximumBytes();
    }

    public long saves() {
        return saves.get();
    }

    public long loads() {
        return loads.get();
    }

    public long recoveries() {
        return recoveries.get();
    }

    public int queuedSaves() {
        return writeQueue.size();
    }

    public long droppedSaves() {
        return writeQueue.dropped();
    }

    public int queuedLoads() {
        return readExecutor.getQueue().size();
    }

    public int inFlightLoads() {
        return inFlightLoads.size();
    }

    public long droppedLoads() {
        return droppedLoads.get();
    }

    /** Completes after a closed repository has drained all accepted writes and stopped its writer. */
    public CompletableFuture<Void> whenDrained() {
        return writerStopped;
    }

    private void performLoad(
            MapTileKey key,
            LoadRequest request
    ) {
        try {
            Optional<TileStore.LoadResult> result;
            Optional<MapTileSnapshot> resolved;
            if (key.layer().kind() == MapLayer.Kind.CAVE) {
                synchronized (caveMutationLock) {
                    result = store.load(key);
                    resolved = publishLoadedTile(key, result, request);
                }
            } else {
                result = store.load(key);
                resolved = publishLoadedTile(key, result, request);
            }
            LoadFinalization finalized = finalizeLoad(key, request, resolved);
            if (!finalized.claimed()) {
                return;
            }
            if (finalized.failure() != null) {
                request.completion().completeExceptionally(finalized.failure());
                return;
            }
            loads.incrementAndGet();
            request.completion().complete(finalized.resolved());
        } catch (IOException failure) {
            boolean claimed = finalizeFailedLoad(key, request);
            try {
                if (claimed) {
                    errorHandler.accept(failure);
                }
            } finally {
                if (claimed) {
                    request.completion().completeExceptionally(failure);
                }
            }
        } catch (RuntimeException failure) {
            if (finalizeFailedLoad(key, request)) {
                request.completion().completeExceptionally(failure);
            }
        }
    }

    /** Removes a request before callbacks run and seals it against the last visible authority. */
    private LoadFinalization finalizeLoad(
            MapTileKey key,
            LoadRequest request,
            Optional<MapTileSnapshot> resolved
    ) {
        synchronized (tileStateLock) {
            if (!inFlightLoads.remove(key, request)) {
                return LoadFinalization.notClaimed();
            }
            Optional<MapTileSnapshot> latest = newest(
                    resolved,
                    newest(active.get(key), writeQueue.latestVisibleTile(key))
            );
            try {
                return LoadFinalization.resolved(request.seal(key, latest));
            } catch (RuntimeException failure) {
                return LoadFinalization.failed(failure);
            }
        }
    }

    private boolean finalizeFailedLoad(MapTileKey key, LoadRequest request) {
        synchronized (tileStateLock) {
            if (!inFlightLoads.remove(key, request)) {
                return false;
            }
            request.sealFailure();
            return true;
        }
    }

    /**
     * Reconciles a disk result with every newer in-memory state. An async load is never allowed
     * to replace a published or queued snapshot with an older disk revision.
     */
    private Optional<MapTileSnapshot> publishLoadedTile(
            MapTileKey key,
            Optional<TileStore.LoadResult> result,
            LoadRequest request
    ) {
        synchronized (tileStateLock) {
            if (closed.get()) {
                return Optional.empty();
            }
            Optional<MapTileSnapshot> current = newest(active.get(key), writeQueue.latestVisibleTile(key));
            long minimumRevision = request.minimumRevision();
            if (result.isEmpty()) {
                if (minimumRevision >= 0L
                        && current.map(MapTileSnapshot::revision).orElse(-1L) < minimumRevision) {
                    throw supersededLoad(key, minimumRevision);
                }
                return current;
            }
            TileStore.LoadResult loaded = result.orElseThrow();
            if (loaded.tile().revision() < minimumRevision) {
                if (current.map(MapTileSnapshot::revision).orElse(-1L) >= minimumRevision) {
                    return current;
                }
                // The newer publication may already be durable and evicted from both the active
                // cache and writer queue. Retrying reads that authority from disk; treating this
                // captured older snapshot as "missing" would let the compute worker build a
                // partial blank tile with a deceptively newer revision.
                throw supersededLoad(key, minimumRevision);
            }
            Optional<MapTileSnapshot> resolved = newest(current, Optional.of(loaded.tile()));
            MapTileSnapshot latest = resolved.orElseThrow();
            active.put(key, latest);
            if (loaded.recoveredFromBackup()) {
                recoveries.incrementAndGet();
            }
            return resolved;
        }
    }

    private void observeInFlightPublication(MapTileSnapshot tile, boolean visibleAuthority) {
        LoadRequest request = inFlightLoads.get(tile.key());
        if (request != null) {
            request.observePublication(tile, visibleAuthority);
        }
    }

    private static SupersededLoadException supersededLoad(MapTileKey key, long minimumRevision) {
        return new SupersededLoadException(
                "Tile load was superseded before publication: " + key + " revision >= " + minimumRevision
        );
    }

    private void runWriter() {
        try {
            try {
                enforceDiskBudget();
            } catch (RuntimeException failure) {
                // Keep the writer alive if an unexpected filesystem/runtime failure escapes validation.
            }
            while (true) {
                Optional<WriteWork> next = writeQueue.take();
                if (next.isEmpty()) {
                    return;
                }
                WriteWork work = next.orElseThrow();
                try {
                    if (work instanceof TileWrite tileWrite) {
                        saveTile(tileWrite.tile());
                    } else if (work instanceof CaveWrite caveWrite) {
                        saveCaveTile(caveWrite);
                    } else if (work instanceof BudgetWrite) {
                        enforceDiskBudget();
                    }
                } catch (RuntimeException failure) {
                    reportUnexpectedWriterFailure(failure);
                    if (work instanceof CaveWrite caveWrite) {
                        caveWrite.completion().completeExceptionally(failure);
                    }
                } finally {
                    writeQueue.complete(work);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            writeQueue.failPending(new IllegalStateException("Tile writer stopped before completing queued work"));
            writerStopped.complete(null);
        }
    }

    private void saveTile(MapTileSnapshot tile) {
        try {
            store.save(tile);
            afterTileSaves(1L);
        } catch (IOException failure) {
            errorHandler.accept(failure);
        }
    }

    private void saveCaveTile(CaveWrite write) {
        try {
            TileStore.CaveSaveResult result;
            List<MapTileSnapshot> cacheEvictions;
            synchronized (caveMutationLock) {
                result = store.saveCaveChunk(
                        write.tile(),
                        write.chunkX(),
                        write.chunkZ()
                );
                synchronized (tileStateLock) {
                    if (closed.get()) {
                        cacheEvictions = List.of();
                    } else {
                        Optional<MapTileSnapshot> current = newest(
                                active.get(result.savedTile().key()),
                                writeQueue.latestVisibleTile(result.savedTile().key())
                        );
                        MapTileSnapshot cacheAuthority = current
                                .filter(candidate -> candidate.revision() > result.savedTile().revision())
                                .orElse(result.savedTile());
                        cacheEvictions = new ArrayList<>(active.put(
                                result.savedTile().key(),
                                cacheAuthority
                        ));
                        observeInFlightPublication(cacheAuthority, true);
                        result.evictedKey().ifPresent(evictedKey -> {
                            Optional<MapTileSnapshot> boundedVictim = active.get(evictedKey)
                                    .map(result.retention()::mask)
                                    .or(() -> result.evictedTile());
                            boundedVictim.ifPresent(victim -> cacheEvictions.addAll(active.put(evictedKey, victim)));
                        });
                    }
                }
            }
            if (result.recoveredRetentionFromBackup()) {
                recoveries.incrementAndGet();
            }
            afterTileSaves(1L + (result.evictedTile().isPresent() ? 1L : 0L));
            write.completion().complete(List.copyOf(cacheEvictions));
        } catch (IOException failure) {
            errorHandler.accept(failure);
            write.completion().completeExceptionally(new UncheckedIOException(failure));
        } catch (RuntimeException failure) {
            write.completion().completeExceptionally(failure);
        }
    }

    private void afterTileSaves(long count) {
        long completedSaves = saves.addAndGet(count);
        if ((completedSaves & 31L) < count) {
            enforceDiskBudget();
        }
    }

    private void enforceDiskBudget() {
        try {
            store.enforceBudget(maximumDiskBytes);
        } catch (IOException failure) {
            errorHandler.accept(failure);
        }
    }

    private void reportUnexpectedWriterFailure(RuntimeException failure) {
        IOException normalized = failure instanceof UncheckedIOException unchecked
                ? unchecked.getCause()
                : new IOException("Unexpected tile writer failure", failure);
        errorHandler.accept(normalized);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        // Stop accepting new work but let the daemon writer drain every already accepted save.
        // Closing remains non-blocking for the client thread; an unexpected writer failure still
        // completes pending cave transactions exceptionally in runWriter's finally block.
        synchronized (tileStateLock) {
            if (activePublicationLease != null) {
                activePublicationLease.invalidate();
                activePublicationLease = null;
            }
            writeQueue.finish();
            active.clear();
        }
        readExecutor.shutdownNow();
        inFlightLoads.forEach((key, request) -> request.completion().complete(Optional.empty()));
        inFlightLoads.clear();
    }

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private static long tileCacheBudget(long configuredBytes) {
        long managed = Math.max(0L, configuredBytes - Math.min(configuredBytes, RENDER_MEMORY_RESERVE_BYTES));
        return managed - writeQueueBudget(configuredBytes);
    }

    private static long writeQueueBudget(long configuredBytes) {
        long managed = Math.max(0L, configuredBytes - Math.min(configuredBytes, RENDER_MEMORY_RESERVE_BYTES));
        return managed / 4L;
    }

    private static Optional<MapTileSnapshot> newest(
            Optional<MapTileSnapshot> preferredOnTie,
            Optional<MapTileSnapshot> candidate
    ) {
        if (preferredOnTie.isEmpty()) {
            return candidate;
        }
        if (candidate.isEmpty()) {
            return preferredOnTie;
        }
        MapTileSnapshot preferred = preferredOnTie.orElseThrow();
        MapTileSnapshot other = candidate.orElseThrow();
        return other.revision() > preferred.revision() ? candidate : preferredOnTie;
    }

    private record LoadFinalization(
            boolean claimed,
            Optional<MapTileSnapshot> resolved,
            RuntimeException failure
    ) {
        private LoadFinalization {
            Objects.requireNonNull(resolved, "resolved");
        }

        private static LoadFinalization notClaimed() {
            return new LoadFinalization(false, Optional.empty(), null);
        }

        private static LoadFinalization resolved(Optional<MapTileSnapshot> resolved) {
            return new LoadFinalization(true, resolved, null);
        }

        private static LoadFinalization failed(RuntimeException failure) {
            return new LoadFinalization(true, Optional.empty(), Objects.requireNonNull(failure, "failure"));
        }
    }

    /** One bounded load request also remembers publications that overtook its disk snapshot. */
    private static final class LoadRequest {
        private final CompletableFuture<Optional<MapTileSnapshot>> completion = new CompletableFuture<>();
        /** Guarded by {@link MapTileRepository#tileStateLock}. */
        private long minimumRevision = -1L;
        private Optional<MapTileSnapshot> publicationOverride = Optional.empty();
        private boolean sealed;

        private CompletableFuture<Optional<MapTileSnapshot>> completion() {
            return completion;
        }

        private synchronized long minimumRevision() {
            return minimumRevision;
        }

        private synchronized void observePublication(
                MapTileSnapshot tile,
                boolean visibleAuthority
        ) {
            if (sealed) {
                return;
            }
            minimumRevision = Math.max(minimumRevision, tile.revision());
            if (visibleAuthority) {
                publicationOverride = newest(publicationOverride, Optional.of(tile));
            }
        }

        /** Linearizes the load result against a publication before completing callbacks. */
        private synchronized Optional<MapTileSnapshot> seal(
                MapTileKey key,
                Optional<MapTileSnapshot> loaded
        ) {
            sealed = true;
            Optional<MapTileSnapshot> resolved = newest(loaded, publicationOverride);
            if (minimumRevision >= 0L
                    && resolved.map(MapTileSnapshot::revision).orElse(-1L) < minimumRevision) {
                throw supersededLoad(key, minimumRevision);
            }
            return resolved;
        }

        private synchronized void sealFailure() {
            sealed = true;
        }
    }

    /** Expected retry signal when a captured disk snapshot loses authority before publication. */
    static final class SupersededLoadException extends RejectedExecutionException {
        private SupersededLoadException(String message) {
            super(message);
        }
    }

    interface StoreOperations {
        Optional<TileStore.LoadResult> load(MapTileKey key) throws IOException;

        void save(MapTileSnapshot tile) throws IOException;

        TileStore.CaveSaveResult saveCaveChunk(MapTileSnapshot tile, int chunkX, int chunkZ) throws IOException;

        void enforceBudget(long maximumBytes) throws IOException;
    }

    private enum PublicationStatus {
        ACCEPTED,
        INVALIDATED,
        SUPERSEDED
    }

    record PublicationResult(PublicationStatus status, List<MapTileSnapshot> evictions) {
        PublicationResult {
            Objects.requireNonNull(status, "status");
            evictions = List.copyOf(evictions);
        }

        boolean accepted() {
            return status == PublicationStatus.ACCEPTED;
        }

        /** Current work must be captured again when a newer or pending authority won the race. */
        boolean retryRecommended() {
            return status == PublicationStatus.SUPERSEDED;
        }

        private static PublicationResult accepted(List<MapTileSnapshot> evictions) {
            return new PublicationResult(PublicationStatus.ACCEPTED, evictions);
        }

        private static PublicationResult invalidated() {
            return new PublicationResult(PublicationStatus.INVALIDATED, List.of());
        }

        private static PublicationResult superseded() {
            return new PublicationResult(PublicationStatus.SUPERSEDED, List.of());
        }
    }

    static final class PublicationLease implements AutoCloseable {
        private final MapTileRepository owner;
        private final long id;
        private final AtomicBoolean invalidated = new AtomicBoolean();

        private PublicationLease(MapTileRepository owner, long id) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.id = id;
        }

        private boolean invalidated() {
            return invalidated.get();
        }

        private void invalidate() {
            invalidated.set(true);
        }

        @Override
        public void close() {
            owner.closePublication(this);
        }

        @Override
        public String toString() {
            return "PublicationLease[" + id + ']';
        }
    }

    private record TileStoreOperations(TileStore delegate) implements StoreOperations {
        private TileStoreOperations {
            Objects.requireNonNull(delegate, "delegate");
        }

        @Override
        public Optional<TileStore.LoadResult> load(MapTileKey key) throws IOException {
            return delegate.load(key);
        }

        @Override
        public void save(MapTileSnapshot tile) throws IOException {
            delegate.save(tile);
        }

        @Override
        public TileStore.CaveSaveResult saveCaveChunk(
                MapTileSnapshot tile,
                int chunkX,
                int chunkZ
        ) throws IOException {
            return delegate.saveCaveChunk(tile, chunkX, chunkZ);
        }

        @Override
        public void enforceBudget(long maximumBytes) throws IOException {
            delegate.enforceBudget(maximumBytes);
        }
    }

    private sealed interface WriteWork permits TileWrite, CaveWrite, BudgetWrite {
    }

    private enum BudgetWrite implements WriteWork {
        INSTANCE
    }

    private record TileWrite(MapTileSnapshot tile) implements WriteWork {
        private TileWrite {
            Objects.requireNonNull(tile, "tile");
        }
    }

    private record CaveWrite(
            MapTileSnapshot tile,
            int chunkX,
            int chunkZ,
            CompletableFuture<List<MapTileSnapshot>> completion
    ) implements WriteWork {
        private CaveWrite {
            Objects.requireNonNull(tile, "tile");
            Objects.requireNonNull(completion, "completion");
        }
    }

    /** One bounded monitor owns both coalesced ordinary saves and ordered cave transactions. */
    private static final class RepositoryWriteQueue {
        private final LinkedHashMap<MapTileKey, MapTileSnapshot> tiles = new LinkedHashMap<>();
        private final ArrayDeque<CaveWrite> caves = new ArrayDeque<>();
        private long maximumBytes;
        private long queuedBytes;
        private long inFlightBytes;
        private WriteWork inFlight;
        private boolean budgetEnforcementPending;
        private boolean closed;
        private long dropped;

        private RepositoryWriteQueue(long maximumBytes) {
            this.maximumBytes = Math.max(0L, maximumBytes);
        }

        synchronized boolean awaitTileCapacity(MapTileSnapshot tile, BooleanSupplier cancelled) {
            Objects.requireNonNull(tile, "tile");
            Objects.requireNonNull(cancelled, "cancelled");
            MapTileKey key = tile.key();
            long weight = tile.estimatedBytes();
            while (!closed && !cancelled.getAsBoolean() && !canAcceptTile(key, weight)) {
                try {
                    wait();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    dropped++;
                    return false;
                }
            }
            return !closed && !cancelled.getAsBoolean();
        }

        synchronized boolean offerTileNow(MapTileSnapshot tile) {
            MapTileKey key = tile.key();
            long weight = tile.estimatedBytes();
            if (closed || !canAcceptTile(key, weight)) {
                return false;
            }
            MapTileSnapshot replaced = tiles.remove(key);
            if (replaced != null) {
                queuedBytes -= replaced.estimatedBytes();
            }
            tiles.put(key, tile);
            queuedBytes += weight;
            notifyAll();
            return true;
        }

        synchronized boolean awaitCaveCapacity(long weight, BooleanSupplier cancelled) {
            Objects.requireNonNull(cancelled, "cancelled");
            while (!closed && !cancelled.getAsBoolean()
                    && (caves.size() >= MAXIMUM_PENDING_CAVE_SAVES || !canAccept(weight, 0L))) {
                try {
                    wait();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    dropped++;
                    return false;
                }
            }
            return !closed && !cancelled.getAsBoolean();
        }

        synchronized boolean offerCaveNow(CaveWrite write) {
            long weight = write.tile().estimatedBytes();
            if (closed || caves.size() >= MAXIMUM_PENDING_CAVE_SAVES || !canAccept(weight, 0L)) {
                return false;
            }
            caves.addLast(write);
            queuedBytes += weight;
            notifyAll();
            return true;
        }

        synchronized void wakeWaiters() {
            notifyAll();
        }

        synchronized void setMaximumBytes(long maximumBytes) {
            this.maximumBytes = Math.max(0L, maximumBytes);
            notifyAll();
        }

        synchronized void offerBudgetEnforcement() {
            if (!closed) {
                budgetEnforcementPending = true;
                notifyAll();
            }
        }

        synchronized Optional<WriteWork> take() throws InterruptedException {
            while (caves.isEmpty() && tiles.isEmpty() && !budgetEnforcementPending && !closed) {
                wait();
            }
            CaveWrite cave = caves.pollFirst();
            if (cave != null) {
                begin(cave, cave.tile().estimatedBytes());
                return Optional.of(cave);
            }
            if (budgetEnforcementPending) {
                budgetEnforcementPending = false;
                return Optional.of(BudgetWrite.INSTANCE);
            }
            var oldest = tiles.entrySet().iterator();
            if (oldest.hasNext()) {
                Map.Entry<MapTileKey, MapTileSnapshot> entry = oldest.next();
                oldest.remove();
                TileWrite write = new TileWrite(entry.getValue());
                begin(write, entry.getValue().estimatedBytes());
                return Optional.of(write);
            }
            return Optional.empty();
        }

        synchronized void complete(WriteWork work) {
            if (!(work instanceof BudgetWrite) && inFlight == work) {
                inFlightBytes = 0L;
                inFlight = null;
            }
            notifyAll();
        }

        synchronized Optional<MapTileSnapshot> latestTile(MapTileKey key) {
            Optional<MapTileSnapshot> latest = latestVisibleTile(key);
            if (inFlight instanceof CaveWrite write && write.tile().key().equals(key)) {
                latest = newest(latest, Optional.of(write.tile()));
            }
            for (CaveWrite write : caves) {
                if (write.tile().key().equals(key)) {
                    latest = newest(latest, Optional.of(write.tile()));
                }
            }
            return latest;
        }

        /** Ordinary writes are immediately visible; cave writes become visible only after commit. */
        synchronized Optional<MapTileSnapshot> latestVisibleTile(MapTileKey key) {
            Optional<MapTileSnapshot> latest = Optional.ofNullable(tiles.get(key));
            if (inFlight instanceof TileWrite write && write.tile().key().equals(key)) {
                latest = newest(latest, Optional.of(write.tile()));
            }
            return latest;
        }

        synchronized int size() {
            return caves.size() + tiles.size() + (budgetEnforcementPending ? 1 : 0);
        }

        synchronized long dropped() {
            return dropped;
        }

        synchronized long outstandingBytes() {
            return queuedBytes + inFlightBytes;
        }

        synchronized long maximumBytes() {
            return maximumBytes;
        }

        synchronized void failPending(RuntimeException failure) {
            CaveWrite cave;
            while ((cave = caves.pollFirst()) != null) {
                cave.completion().completeExceptionally(failure);
            }
            tiles.clear();
            queuedBytes = 0L;
            inFlightBytes = 0L;
            inFlight = null;
            budgetEnforcementPending = false;
            closed = true;
            notifyAll();
        }

        synchronized void finish() {
            closed = true;
            notifyAll();
        }

        private boolean canAcceptTile(MapTileKey key, long weight) {
            MapTileSnapshot replaced = tiles.get(key);
            if (replaced == null && tiles.size() >= MAXIMUM_PENDING_SAVES) {
                return false;
            }
            long replacedWeight = replaced == null ? 0L : replaced.estimatedBytes();
            return canAccept(weight, replacedWeight);
        }

        private boolean canAccept(long weight, long replacedWeight) {
            long remaining = queuedBytes + inFlightBytes - replacedWeight;
            return remaining + weight <= maximumBytes || remaining == 0L;
        }

        private void begin(WriteWork work, long weight) {
            queuedBytes -= weight;
            inFlightBytes = weight;
            inFlight = work;
        }
    }
}
