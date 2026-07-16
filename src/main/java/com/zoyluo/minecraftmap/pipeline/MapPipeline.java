package com.zoyluo.minecraftmap.pipeline;

import com.zoyluo.minecraftmap.capture.ChunkMapSnapshot;
import com.zoyluo.minecraftmap.capture.DetailedColorizer;
import com.zoyluo.minecraftmap.capture.FastColorizer;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTile;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public final class MapPipeline implements AutoCloseable {
    private static final long MAXIMUM_RESOLVED_LOAD_BYTES = 8L * 1024L * 1024L;
    private record ChunkJobKey(long sessionId, String dimensionId, String layer, int chunkX, int chunkZ) {
        static ChunkJobKey from(ChunkJob job) {
            ChunkMapSnapshot snapshot = job.snapshot();
            return new ChunkJobKey(
                    snapshot.sessionId(),
                    snapshot.dimensionId(),
                    snapshot.layer().storageName(),
                    snapshot.chunkX(),
                    snapshot.chunkZ()
            );
        }
    }

    /** Latest accepted snapshot for one layer-specific chunk work key. */
    private record ChunkPositionKey(
            long sessionId,
            String profileId,
            String dimensionId,
            String layer,
            int chunkX,
            int chunkZ
    ) {
        static ChunkPositionKey from(ChunkJob job) {
            ChunkMapSnapshot snapshot = job.snapshot();
            return new ChunkPositionKey(
                    snapshot.sessionId(),
                    snapshot.profileId(),
                    snapshot.dimensionId(),
                    snapshot.layer().storageName(),
                    snapshot.chunkX(),
                    snapshot.chunkZ()
            );
        }
    }

    private record ChunkJob(
            ChunkMapSnapshot snapshot,
            long sequence,
            boolean loadResolved,
            Optional<MapTileSnapshot> loadedBase,
            int durableReloads,
            JobAuthority authority
    ) {
        private ChunkJob {
            Objects.requireNonNull(snapshot, "snapshot");
            loadedBase = Objects.requireNonNull(loadedBase, "loadedBase");
            if (durableReloads < 0 || durableReloads > 1) {
                throw new IllegalArgumentException("durableReloads is outside its bounded range");
            }
            Objects.requireNonNull(authority, "authority");
        }

        private static ChunkJob pending(
                ChunkMapSnapshot snapshot,
                long sequence,
                JobAuthority authority
        ) {
            return new ChunkJob(snapshot, sequence, false, Optional.empty(), 0, authority);
        }

        private ChunkJob resolved(Optional<MapTileSnapshot> loaded, long retainedBytes) {
            authority.retainLoadedBytes(retainedBytes);
            return new ChunkJob(snapshot, sequence, true, loaded, durableReloads, authority);
        }

        private ChunkJob reload() {
            return new ChunkJob(snapshot, sequence, false, Optional.empty(), durableReloads + 1, authority);
        }
    }

    private final long sessionId;
    private final MapTileRepository repository;
    private final DetailedColorizer colorizer;
    private final FastColorizer fastColorizer;
    private final boolean detailedRendering;
    private final CoalescingWorkQueue<ChunkJobKey, ChunkJob> queue;
    private final ConcurrentHashMap<ChunkPositionKey, Long> latestJobs = new ConcurrentHashMap<>();
    private final Thread worker;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong processed = new AtomicLong();
    private final AtomicLong submittedSequence = new AtomicLong();
    private final Consumer<RuntimeException> errorHandler;
    private final Consumer<ChunkMapSnapshot> retryHandler;
    private final boolean closeRepositoryOnClose;
    private final ResolvedLoadBudget resolvedLoadBudget = new ResolvedLoadBudget(MAXIMUM_RESOLVED_LOAD_BYTES);
    private final MapTileRepository.PublicationLease publicationLease;
    private final TileAuthorityTracker tileAuthorities = new TileAuthorityTracker();

    public MapPipeline(long sessionId, MapTileRepository repository, Consumer<RuntimeException> errorHandler) {
        this(sessionId, repository, true, true, errorHandler, ignored -> {
        });
    }

    public MapPipeline(
            long sessionId,
            MapTileRepository repository,
            boolean detailedRendering,
            Consumer<RuntimeException> errorHandler
    ) {
        this(sessionId, repository, detailedRendering, true, errorHandler, ignored -> {
        });
    }

    public MapPipeline(
            long sessionId,
            MapTileRepository repository,
            boolean detailedRendering,
            boolean closeRepositoryOnClose,
            Consumer<RuntimeException> errorHandler
    ) {
        this(sessionId, repository, detailedRendering, closeRepositoryOnClose, errorHandler, ignored -> {
        });
    }

    public MapPipeline(
            long sessionId,
            MapTileRepository repository,
            boolean detailedRendering,
            boolean closeRepositoryOnClose,
            Consumer<RuntimeException> errorHandler,
            Consumer<ChunkMapSnapshot> retryHandler
    ) {
        this.sessionId = sessionId;
        this.repository = Objects.requireNonNull(repository, "repository");
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler");
        this.retryHandler = Objects.requireNonNull(retryHandler, "retryHandler");
        this.colorizer = new DetailedColorizer();
        this.fastColorizer = new FastColorizer();
        this.detailedRendering = detailedRendering;
        this.closeRepositoryOnClose = closeRepositoryOnClose;
        this.queue = new CoalescingWorkQueue<>(512, ChunkJobKey::from);
        this.publicationLease = repository.openPublicationLease();
        this.worker = new Thread(this::runWorker, "minecraft-map-compute");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    public boolean submit(ChunkMapSnapshot snapshot) {
        if (closed.get() || snapshot.sessionId() != sessionId) {
            return false;
        }
        long sequence = submittedSequence.incrementAndGet();
        JobAuthority authority;
        try {
            authority = tileAuthorities.retain(tileKey(snapshot));
        } catch (RejectedExecutionException closedDuringSubmit) {
            return false;
        }
        ChunkJob job = ChunkJob.pending(snapshot, sequence, authority);
        ChunkPositionKey key = ChunkPositionKey.from(job);
        latestJobs.put(key, sequence);
        CoalescingWorkQueue.OfferResult<ChunkJob> result = queue.offerTracked(job);
        result.evicted().ifPresent(this::discard);
        if (!result.accepted()) {
            latestJobs.remove(key, sequence);
            finish(job);
        }
        return result.accepted();
    }

    public Optional<MapTileSnapshot> activeTile(MapTileKey key) {
        return repository.active(key);
    }

    public long processedJobs() {
        return processed.get();
    }

    public int queuedJobs() {
        return queue.size();
    }

    public long droppedJobs() {
        return queue.dropped();
    }

    int trackedAuthorityCount() {
        return tileAuthorities.size();
    }

    long retainedResolvedLoadBytes() {
        return resolvedLoadBudget.retainedBytes();
    }

    private void runWorker() {
        while (!closed.get()) {
            try {
                Optional<ChunkJob> next = queue.take();
                if (next.isEmpty()) {
                    return;
                }
                ChunkJob job = next.orElseThrow();
                try {
                    process(job);
                } catch (RuntimeException failure) {
                    finish(job);
                    throw failure;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException failure) {
                errorHandler.accept(failure);
            }
        }
    }

    private void process(ChunkJob job) {
        ChunkMapSnapshot chunk = job.snapshot();
        if (!isCurrent(job)) {
            finish(job);
            return;
        }
        int blockX = chunk.chunkX() << 4;
        int blockZ = chunk.chunkZ() << 4;
        MapTileKey tileKey = job.authority().key();
        if (!job.loadResolved()) {
            resolveLoad(job);
            return;
        }

        Optional<MapTileSnapshot> activeBase = repository.active(tileKey);
        Optional<MapTileSnapshot> loadedBase = job.loadedBase();
        if (requiresDurableReload(
                activeBase,
                loadedBase,
                tileAuthorities.minimumRevision(tileKey)
        )) {
            // A sibling chunk already published from the same original disk base, but its write
            // has since completed and the active LRU no longer retains it. Re-read the now newer
            // durable tile instead of applying this chunk to the stale base and tying its revision.
            if (job.durableReloads() >= 1) {
                // A successful save makes one fresh read sufficient. If the floor is still absent,
                // the writer most likely reported a persistence failure; return this chunk to the
                // bounded dirty source instead of spinning on disk while sibling jobs retain it.
                retryIfCurrent(job);
                finish(job);
            } else {
                job.authority().releaseLoadedBytes(resolvedLoadBudget);
                resolveLoad(job.reload());
            }
            return;
        }

        try {
            MapTile tile = activeBase
                    .or(() -> loadedBase)
                    .map(MapTile::fromSnapshot)
                    .orElseGet(() -> new MapTile(tileKey));

            if (!isCurrent(job)) {
                return;
            }

            for (int localZ = 0; localZ < ChunkMapSnapshot.WIDTH; localZ++) {
                for (int localX = 0; localX < ChunkMapSnapshot.WIDTH; localX++) {
                    MapSample sample = detailedRendering
                            ? colorizer.colorize(chunk, localX, localZ)
                            : fastColorizer.colorize(chunk, localX, localZ);
                    int worldX = blockX + localX;
                    int worldZ = blockZ + localZ;
                    tile.put(tileKey.localX(worldX), tileKey.localZ(worldZ), sample);
                }
            }
            if (!isCurrent(job)) {
                return;
            }
            MapTileSnapshot completed = tile.snapshot();
            MapTileRepository.PublicationResult published;
            if (chunk.layer().kind() == MapLayer.Kind.CAVE) {
                published = repository.publishCaveChunk(
                        publicationLease,
                        completed,
                        chunk.chunkX(),
                        chunk.chunkZ()
                );
            } else {
                published = repository.publish(publicationLease, completed);
            }
            if (published.accepted()) {
                tileAuthorities.observe(tileKey, completed.revision());
                processed.incrementAndGet();
            } else if (published.retryRecommended()) {
                // A newer committed or still-pending write won admission. This snapshot may
                // contain a different chunk update, so return it to the bounded dirty source
                // instead of silently treating a revision tie as completed work.
                retryIfCurrent(job);
            }
        } finally {
            finish(job);
        }
    }

    private void resolveLoad(ChunkJob job) {
        Optional<MapTileSnapshot> active = repository.active(job.authority().key());
        if (active.isPresent()) {
            process(job.resolved(active, 0L));
            return;
        }
        repository.load(job.authority().key()).whenComplete((loaded, failure) -> {
            boolean handedOff = false;
            try {
                if (!isCurrent(job)) {
                    return;
                }
                if (failure != null) {
                    RuntimeException normalized = asRuntimeException(failure);
                    Throwable cause = rootCause(failure);
                    if (cause instanceof RejectedExecutionException) {
                        retryIfCurrent(job);
                    }
                    if (!(cause instanceof MapTileRepository.SupersededLoadException)) {
                        errorHandler.accept(normalized);
                    }
                    return;
                }
                long retainedBytes = loaded.map(MapTileSnapshot::estimatedBytes).orElse(0L);
                if (!resolvedLoadBudget.tryAcquire(retainedBytes)) {
                    retryIfCurrent(job);
                    return;
                }
                ChunkJob resolved = job.resolved(loaded, retainedBytes);
                if (!isCurrent(resolved)) {
                    return;
                }
                CoalescingWorkQueue.OfferResult<ChunkJob> offered = queue.offerTracked(
                        resolved,
                        (existing, incoming) -> incoming.sequence() >= existing.sequence()
                );
                offered.evicted().ifPresent(this::discard);
                if (!offered.accepted()) {
                    retryIfCurrent(resolved);
                    return;
                }
                handedOff = true;
            } finally {
                if (!handedOff) {
                    finish(job);
                }
            }
        });
    }

    private boolean isCurrent(ChunkJob job) {
        return !closed.get()
                && job.snapshot().sessionId() == sessionId
                && latestJobs.getOrDefault(ChunkPositionKey.from(job), Long.MIN_VALUE) == job.sequence();
    }

    private void forgetIfCurrent(ChunkJob job) {
        latestJobs.remove(ChunkPositionKey.from(job), job.sequence());
    }

    private void discard(ChunkJob job) {
        finish(job);
    }

    private void retryIfCurrent(ChunkJob job) {
        if (!isCurrent(job)) {
            return;
        }
        try {
            retryHandler.accept(job.snapshot());
        } catch (RuntimeException retryFailure) {
            errorHandler.accept(retryFailure);
        }
    }

    private void finish(ChunkJob job) {
        if (job.authority().finish(resolvedLoadBudget)) {
            forgetIfCurrent(job);
        }
    }

    private static MapTileKey tileKey(ChunkMapSnapshot snapshot) {
        return MapTileKey.forBlock(
                snapshot.profileId(),
                snapshot.dimensionId(),
                snapshot.layer(),
                snapshot.chunkX() << 4,
                snapshot.chunkZ() << 4
        );
    }

    static boolean requiresDurableReload(
            Optional<MapTileSnapshot> activeBase,
            Optional<MapTileSnapshot> loadedBase,
            long minimumRevision
    ) {
        Objects.requireNonNull(activeBase, "activeBase");
        Objects.requireNonNull(loadedBase, "loadedBase");
        return activeBase.isEmpty()
                && minimumRevision >= 0L
                && loadedBase.map(base -> base.revision() < minimumRevision).orElse(true);
    }

    private static RuntimeException asRuntimeException(Throwable failure) {
        Throwable unwrapped = rootCause(failure);
        return unwrapped instanceof RuntimeException runtime
                ? runtime
                : new IllegalStateException("Asynchronous tile load failed", unwrapped);
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        publicationLease.close();
        resolvedLoadBudget.close();
        queue.closeAndDiscard().forEach(this::finish);
        latestJobs.clear();
        tileAuthorities.close();
        worker.interrupt();
        if (closeRepositoryOnClose) {
            repository.close();
        }
    }

    static final class ResolvedLoadBudget {
        private final long maximumBytes;
        private long retainedBytes;
        private boolean closed;

        ResolvedLoadBudget(long maximumBytes) {
            if (maximumBytes <= 0L) {
                throw new IllegalArgumentException("maximumBytes must be positive");
            }
            this.maximumBytes = maximumBytes;
        }

        synchronized boolean tryAcquire(long bytes) {
            if (bytes < 0L) {
                throw new IllegalArgumentException("bytes cannot be negative");
            }
            if (closed || bytes > maximumBytes || retainedBytes + bytes > maximumBytes) {
                return false;
            }
            retainedBytes += bytes;
            return true;
        }

        synchronized void release(long bytes) {
            retainedBytes = Math.max(0L, retainedBytes - bytes);
            notifyAll();
        }

        synchronized void close() {
            closed = true;
            notifyAll();
        }

        synchronized long retainedBytes() {
            return retainedBytes;
        }
    }

    /** Bounded by accepted jobs; retains only a revision floor, never tile pixel arrays. */
    private static final class TileAuthorityTracker {
        private final Map<MapTileKey, AuthorityState> states = new HashMap<>();
        private boolean closed;

        private synchronized JobAuthority retain(MapTileKey key) {
            if (closed) {
                throw new RejectedExecutionException("Tile authority tracker is closed");
            }
            AuthorityState state = states.computeIfAbsent(key, ignored -> new AuthorityState());
            state.references++;
            return new JobAuthority(this, key);
        }

        private synchronized void observe(MapTileKey key, long revision) {
            AuthorityState state = states.get(key);
            if (state != null) {
                state.minimumRevision = Math.max(state.minimumRevision, revision);
            }
        }

        private synchronized long minimumRevision(MapTileKey key) {
            AuthorityState state = states.get(key);
            return state == null ? -1L : state.minimumRevision;
        }

        private synchronized void release(MapTileKey key) {
            AuthorityState state = states.get(key);
            if (state == null) {
                return;
            }
            if (--state.references == 0) {
                states.remove(key);
            }
        }

        private synchronized void close() {
            closed = true;
            states.clear();
        }

        private synchronized int size() {
            return states.size();
        }

        private static final class AuthorityState {
            private int references;
            private long minimumRevision = -1L;
        }
    }

    private static final class JobAuthority {
        private final TileAuthorityTracker owner;
        private final MapTileKey key;
        private final AtomicBoolean finished = new AtomicBoolean();
        private final AtomicLong retainedBytes = new AtomicLong();

        private JobAuthority(TileAuthorityTracker owner, MapTileKey key) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.key = Objects.requireNonNull(key, "key");
        }

        private MapTileKey key() {
            return key;
        }

        private void retainLoadedBytes(long bytes) {
            if (bytes < 0L || !retainedBytes.compareAndSet(0L, bytes)) {
                throw new IllegalStateException("Resolved load bytes are already retained");
            }
        }

        private void releaseLoadedBytes(ResolvedLoadBudget budget) {
            long bytes = retainedBytes.getAndSet(0L);
            if (bytes > 0L) {
                budget.release(bytes);
            }
        }

        private boolean finish(ResolvedLoadBudget budget) {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            releaseLoadedBytes(budget);
            owner.release(key);
            return true;
        }
    }
}
