package com.zoyluo.minecraftmap.pipeline;

import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTile;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.persistence.CaveLayerRetention;
import com.zoyluo.minecraftmap.persistence.TileStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Deterministic adversarial checks for repository read/write latest-value authority. */
public final class MapTileRepositoryConcurrencyVerification {
    private static final long WAIT_SECONDS = 5L;

    private MapTileRepositoryConcurrencyVerification() {
    }

    public static int verify() throws Exception {
        int checks = 0;
        checks += verifyIoFailureIsNotMissing();
        checks += verifyPendingWriteRemainsReadableAfterEviction();
        checks += verifyLateDiskLoadCannotReplacePublishedRevision();
        checks += verifyLateDiskLoadRetriesAfterDurablePublicationEviction();
        checks += verifyPendingCaveWriteIsInvisibleUntilCommit();
        checks += verifyReaderSaturationIsExplicitFailure();
        checks += verifySupersededPublisherCannotRollbackAuthority();
        checks += verifyLeaseInvalidationWinsBlockedAdmissionRace();
        checks += verifyWriteBackpressureNeverOwnsRenderStateLock();
        return checks;
    }

    private static int verifyIoFailureIsNotMissing() throws Exception {
        FakeStore store = new FakeStore();
        store.loadFailure = new IOException("transient fixture failure");
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        try {
            CompletableFuture<Optional<MapTileSnapshot>> loaded = repository.load(key(0));
            boolean exceptional = false;
            try {
                loaded.get(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                exceptional = expected.getCause() instanceof IOException;
            }
            check(exceptional, "temporary I/O failure is distinct from a genuinely missing tile");
            check(reported.size() == 1, "temporary I/O failure reaches repository diagnostics once");
            check(store.savedRevisions.isEmpty(), "a failed read never creates or saves a blank replacement tile");
            return 3;
        } finally {
            close(repository);
        }
    }

    private static int verifyPendingCaveWriteIsInvisibleUntilCommit() throws Exception {
        FakeStore store = new FakeStore();
        MapTileKey key = caveKey(0);
        store.tiles.put(key, snapshot(key, 1));
        store.blockLoads = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        AtomicReference<Throwable> publisherFailure = new AtomicReference<>();
        CountDownLatch publisherFinished = new CountDownLatch(1);
        try {
            CompletableFuture<Optional<MapTileSnapshot>> loading = repository.load(key);
            check(store.loadEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "cave load captures the last committed revision");

            MapTileSnapshot pending = snapshot(key, 2);
            Thread publisher = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    repository.publishCaveChunk(pending, 0, 0);
                } catch (Throwable failure) {
                    publisherFailure.set(failure);
                } finally {
                    publisherFinished.countDown();
                }
            });
            long admissionDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (repository.queuedSaveBytes() == 0L && System.nanoTime() < admissionDeadline) {
                Thread.onSpinWait();
            }
            check(repository.queuedSaveBytes() > 0L,
                    "pending cave publication is admitted before the old load resumes");
            check(repository.active(key).isEmpty(),
                    "uncommitted cave pixels never become active read authority");

            store.releaseLoad.countDown();
            boolean superseded = false;
            try {
                loading.get(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                superseded = expected.getCause() instanceof RejectedExecutionException;
            }
            check(superseded,
                    "a captured cave read below the pending revision floor retries instead of exposing raw pixels");
            check(publisherFinished.await(WAIT_SECONDS, TimeUnit.SECONDS)
                            && publisherFailure.get() == null
                            && repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == 2L,
                    "the cave snapshot becomes visible only after its retention transaction commits");
            publisher.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            return 5;
        } finally {
            store.releaseLoad.countDown();
            close(repository);
            check(reported.isEmpty(), "pending-cave visibility fixture reports no I/O failures");
        }
    }

    private static int verifyPendingWriteRemainsReadableAfterEviction() throws Exception {
        FakeStore store = new FakeStore();
        store.blockSaves = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        MapTileKey key = key(1);
        MapTileSnapshot newest = snapshot(key, 2);
        try {
            repository.publish(newest);
            check(store.saveEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "writer takes the accepted snapshot into its in-flight slot");
            repository.reconfigure(0L, 64L * 1024L * 1024L);
            check(repository.activeTileCount() == 0, "active LRU fixture evicts the tile completely");
            check(repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == 2L,
                    "in-flight newest snapshot remains the authoritative read after active eviction");
            return 3;
        } finally {
            store.releaseSave.countDown();
            close(repository);
            check(reported.isEmpty(), "pending-write authority fixture reports no I/O failures");
        }
    }

    private static int verifyLateDiskLoadCannotReplacePublishedRevision() throws Exception {
        FakeStore store = new FakeStore();
        MapTileKey key = key(2);
        store.tiles.put(key, snapshot(key, 1));
        store.blockLoads = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        try {
            CompletableFuture<Optional<MapTileSnapshot>> loading = repository.load(key);
            check(store.loadEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "disk load captures the old revision before publication");
            repository.publish(snapshot(key, 2));
            store.releaseLoad.countDown();
            Optional<MapTileSnapshot> resolved = loading.get(WAIT_SECONDS, TimeUnit.SECONDS);
            check(resolved.map(MapTileSnapshot::revision).orElse(-1L) == 2L,
                    "load completion resolves to the newer published revision");
            check(repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == 2L,
                    "late disk completion cannot roll active memory back");
            check(reported.isEmpty(), "load/publication race reports no I/O failures");
            return 4;
        } finally {
            store.releaseLoad.countDown();
            close(repository);
        }
    }

    private static int verifyLateDiskLoadRetriesAfterDurablePublicationEviction() throws Exception {
        FakeStore store = new FakeStore();
        MapTileKey key = key(3);
        store.tiles.put(key, snapshot(key, 1));
        store.blockLoads = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        try {
            CompletableFuture<Optional<MapTileSnapshot>> loading = repository.load(key);
            check(store.loadEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "durable-eviction fixture captures the old disk revision");
            repository.publish(snapshot(key, 2));
            check(store.saveCompleted.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "newer publication reaches durable storage before the old load resumes");
            repository.reconfigure(0L, 64L * 1024L * 1024L);
            check(repository.active(key).isEmpty(),
                    "newer authority is absent from active and writer memory after durable eviction");
            store.releaseLoad.countDown();

            boolean superseded = false;
            try {
                loading.get(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                superseded = expected.getCause() instanceof RejectedExecutionException;
            }
            check(superseded,
                    "captured old load completes as retryable superseded work, never as missing or authority");
            check(repository.active(key).isEmpty(),
                    "superseded disk result cannot repopulate the active cache with the old revision");

            long removalDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (repository.inFlightLoads() != 0 && System.nanoTime() < removalDeadline) {
                Thread.onSpinWait();
            }
            Optional<MapTileSnapshot> retried = repository.load(key).get(WAIT_SECONDS, TimeUnit.SECONDS);
            check(retried.map(MapTileSnapshot::revision).orElse(-1L) == 2L,
                    "a retry reads the newer durable revision after the stale request is removed");
            check(reported.isEmpty(), "superseded-load retry is not reported as filesystem failure");
            return 7;
        } finally {
            store.releaseLoad.countDown();
            close(repository);
        }
    }

    private static int verifyReaderSaturationIsExplicitFailure() throws Exception {
        FakeStore store = new FakeStore();
        store.blockLoads = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        List<CompletableFuture<Optional<MapTileSnapshot>>> loads = new ArrayList<>();
        try {
            for (int index = 0; index < 160; index++) {
                loads.add(repository.load(key(100 + index)));
            }
            check(store.loadEntered.await(WAIT_SECONDS, TimeUnit.SECONDS), "reader saturation fixture blocks its lane");
            long rejected = loads.stream().filter(CompletableFuture::isCompletedExceptionally).count();
            check(rejected > 0L && repository.droppedLoads() == rejected,
                    "reader overflow completes exceptionally and is counted instead of returning missing");
            check(loads.stream()
                            .filter(future -> future.isDone() && !future.isCompletedExceptionally())
                            .noneMatch(future -> future.join().isEmpty()),
                    "reader overflow never fabricates Optional.empty while blocked");
            return 3;
        } finally {
            store.releaseLoad.countDown();
            close(repository);
        }
    }

    private static int verifySupersededPublisherCannotRollbackAuthority() throws Exception {
        FakeStore store = new FakeStore();
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        MapTileKey key = key(400);
        MapTileRepository.PublicationLease stale = repository.openPublicationLease();
        MapTileRepository.PublicationLease current = repository.openPublicationLease();
        try {
            MapTileRepository.PublicationResult currentResult =
                    repository.publish(current, snapshot(key, 1));
            MapTileRepository.PublicationResult staleResult =
                    repository.publish(stale, snapshot(key, 2));
            check(currentResult.accepted(), "current publication lease admits its snapshot");
            check(!staleResult.accepted(), "a superseded publication lease is rejected atomically");
            check(repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == 1L,
                    "even a numerically newer stale-generation snapshot cannot roll authority back");
            return 3;
        } finally {
            stale.close();
            current.close();
            close(repository);
            check(reported.isEmpty(), "publication-lease fixture reports no I/O failures");
        }
    }

    private static int verifyLeaseInvalidationWinsBlockedAdmissionRace() throws Exception {
        FakeStore store = new FakeStore();
        store.blockSaves = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        MapTileRepository.PublicationLease stale = repository.openPublicationLease();
        AtomicReference<MapTileRepository.PublicationResult> staleResult = new AtomicReference<>();
        AtomicReference<Throwable> threadFailure = new AtomicReference<>();
        CountDownLatch staleFinished = new CountDownLatch(1);
        MapTileKey rejectedKey;
        MapTileRepository.PublicationLease current = null;
        try {
            MapTileSnapshot first = snapshot(key(450), 1);
            repository.publish(first);
            check(store.saveEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "lease race fixture blocks one writer save");
            int outstandingCapacity = Math.max(
                    1,
                    (int) (repository.writeQueueBudgetBytes() / first.estimatedBytes())
            );
            for (int index = 1; index < outstandingCapacity; index++) {
                repository.publish(snapshot(key(450 + index), 1));
            }
            rejectedKey = key(450 + outstandingCapacity);
            Thread publisher = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    staleResult.set(repository.publish(stale, snapshot(rejectedKey, 1)));
                } catch (Throwable failure) {
                    threadFailure.set(failure);
                } finally {
                    staleFinished.countDown();
                }
            });
            check(!staleFinished.await(100L, TimeUnit.MILLISECONDS),
                    "old publisher waits outside the render-state lock at full capacity");
            current = repository.openPublicationLease();
            check(staleFinished.await(1L, TimeUnit.SECONDS),
                    "opening the new lease wakes the blocked old publisher");
            publisher.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            check(threadFailure.get() == null && staleResult.get() != null
                            && !staleResult.get().accepted(),
                    "the final admission check rejects the invalidated lease");
            check(repository.active(rejectedKey).isEmpty(),
                    "invalidated work never enters active memory or the write queue");
            return 4;
        } finally {
            store.releaseSave.countDown();
            stale.close();
            if (current != null) {
                current.close();
            }
            close(repository);
            check(reported.isEmpty(), "lease admission race reports no I/O failures");
        }
    }

    private static int verifyWriteBackpressureNeverOwnsRenderStateLock() throws Exception {
        FakeStore store = new FakeStore();
        store.blockSaves = true;
        List<IOException> reported = new ArrayList<>();
        MapTileRepository repository = repository(store, reported);
        AtomicReference<Throwable> threadFailure = new AtomicReference<>();
        CountDownLatch blockedPublishFinished = new CountDownLatch(1);
        CountDownLatch readFinished = new CountDownLatch(1);
        AtomicBoolean readSawTile = new AtomicBoolean();
        try {
            MapTileSnapshot first = snapshot(key(500), 1);
            repository.publish(first);
            check(store.saveEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "writer backpressure fixture owns one in-flight save");
            int outstandingCapacity = Math.max(
                    1,
                    (int) (repository.writeQueueBudgetBytes() / first.estimatedBytes())
            );
            for (int index = 1; index < outstandingCapacity; index++) {
                repository.publish(snapshot(key(500 + index), 1));
            }

            Thread blockedPublisher = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    repository.publish(snapshot(key(500 + outstandingCapacity), 1));
                } catch (Throwable failure) {
                    threadFailure.compareAndSet(null, failure);
                } finally {
                    blockedPublishFinished.countDown();
                }
            });
            check(!blockedPublishFinished.await(100L, TimeUnit.MILLISECONDS),
                    "a full write budget applies backpressure to the compute publisher");

            Thread renderReader = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    readSawTile.set(repository.active(first.key()).isPresent());
                } catch (Throwable failure) {
                    threadFailure.compareAndSet(null, failure);
                } finally {
                    readFinished.countDown();
                }
            });
            boolean renderReturned = readFinished.await(1L, TimeUnit.SECONDS);
            store.releaseSave.countDown();
            check(renderReturned,
                    "render-side active lookup remains available while a publisher awaits write capacity");
            check(blockedPublishFinished.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "publisher resumes after the writer releases capacity");
            blockedPublisher.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            renderReader.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            check(threadFailure.get() == null && readSawTile.get(),
                    "backpressure fixture completes without hidden thread failure or lost authority");
            return 5;
        } finally {
            store.releaseSave.countDown();
            close(repository);
            check(reported.isEmpty(), "write-backpressure fixture reports no I/O failures");
        }
    }

    private static MapTileRepository repository(FakeStore store, List<IOException> reported) {
        return new MapTileRepository(
                store,
                32L * 1024L * 1024L,
                64L * 1024L * 1024L,
                reported::add
        );
    }

    private static void close(MapTileRepository repository) throws Exception {
        repository.close();
        repository.whenDrained().get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static MapTileKey key(int tileX) {
        return new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), tileX, 0);
    }

    private static MapTileKey caveKey(int tileX) {
        return new MapTileKey("profile", "minecraft:overworld", MapLayer.caveAt(32), tileX, 0);
    }

    private static MapTileSnapshot snapshot(MapTileKey key, int revision) {
        MapTile tile = new MapTile(key);
        for (int index = 0; index < revision; index++) {
            tile.put(0, 0, new MapSample(
                    0xFF000000 | revision,
                    (short) revision,
                    "minecraft:plains",
                    "minecraft:stone",
                    (byte) 0,
                    MapSample.FLAG_EXPLORED
            ));
        }
        return tile.snapshot();
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed repository concurrency scenario: " + scenario);
        }
    }

    private static final class FakeStore implements MapTileRepository.StoreOperations {
        private final Map<MapTileKey, MapTileSnapshot> tiles = new ConcurrentHashMap<>();
        private final List<Long> savedRevisions = new ArrayList<>();
        private final CountDownLatch loadEntered = new CountDownLatch(1);
        private final CountDownLatch releaseLoad = new CountDownLatch(1);
        private final CountDownLatch saveEntered = new CountDownLatch(1);
        private final CountDownLatch saveCompleted = new CountDownLatch(1);
        private final CountDownLatch releaseSave = new CountDownLatch(1);
        private volatile boolean blockLoads;
        private volatile boolean blockSaves;
        private volatile IOException loadFailure;

        @Override
        public Optional<TileStore.LoadResult> load(MapTileKey key) throws IOException {
            MapTileSnapshot captured = tiles.get(key);
            loadEntered.countDown();
            if (blockLoads) {
                await(releaseLoad, "load");
            }
            if (loadFailure != null) {
                throw loadFailure;
            }
            return Optional.ofNullable(captured).map(tile -> new TileStore.LoadResult(tile, false));
        }

        @Override
        public void save(MapTileSnapshot tile) throws IOException {
            saveEntered.countDown();
            if (blockSaves) {
                await(releaseSave, "save");
            }
            tiles.put(tile.key(), tile);
            synchronized (savedRevisions) {
                savedRevisions.add(tile.revision());
            }
            saveCompleted.countDown();
        }

        @Override
        public TileStore.CaveSaveResult saveCaveChunk(
                MapTileSnapshot tile,
                int chunkX,
                int chunkZ
        ) {
            CaveLayerRetention retention = CaveLayerRetention.empty(CaveLayerRetention.Key.from(tile.key()))
                    .touch(chunkX, chunkZ, tile.key().layer().index())
                    .retention();
            MapTileSnapshot saved = retention.mask(tile);
            tiles.put(saved.key(), saved);
            synchronized (savedRevisions) {
                savedRevisions.add(saved.revision());
            }
            return new TileStore.CaveSaveResult(
                    saved,
                    Optional.empty(),
                    Optional.empty(),
                    retention,
                    false
            );
        }

        @Override
        public void enforceBudget(long maximumBytes) {
        }

        private static void await(CountDownLatch latch, String operation) throws IOException {
            try {
                if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("Timed out waiting to release fixture " + operation);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Fixture " + operation + " interrupted", interrupted);
            }
        }
    }
}
