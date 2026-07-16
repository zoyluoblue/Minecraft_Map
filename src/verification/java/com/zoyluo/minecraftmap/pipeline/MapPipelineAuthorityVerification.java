package com.zoyluo.minecraftmap.pipeline;

import com.zoyluo.minecraftmap.capture.ChunkMapSnapshot;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTile;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.persistence.CaveLayerRetention;
import com.zoyluo.minecraftmap.persistence.TileStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Deterministic checks for the stale resolved-base guard used after active-cache eviction. */
public final class MapPipelineAuthorityVerification {
    private MapPipelineAuthorityVerification() {
    }

    private static final long WAIT_SECONDS = 5L;

    public static int verify() throws Exception {
        int checks = verifyResolvedBasePredicate();
        checks += verifyThrowingCallbacksStillReleaseAuthority();
        return checks + verifyPendingCaveConflictReturnsCurrentWorkToDirtySource();
    }

    private static int verifyResolvedBasePredicate() {
        MapTileKey key = new MapTileKey(
                "profile",
                "minecraft:overworld",
                MapLayer.surface(),
                0,
                0
        );
        MapTileSnapshot revisionOne = snapshot(key, 1);
        MapTileSnapshot revisionTwo = snapshot(key, 2);
        int checks = 0;

        check(MapPipeline.requiresDurableReload(
                        Optional.empty(), Optional.of(revisionOne), revisionTwo.revision()),
                "a sibling publication makes an evicted loaded base stale");
        checks++;
        check(!MapPipeline.requiresDurableReload(
                        Optional.of(revisionTwo), Optional.of(revisionOne), revisionTwo.revision()),
                "active or queued authority wins without another disk read");
        checks++;
        check(!MapPipeline.requiresDurableReload(
                        Optional.empty(), Optional.of(revisionTwo), revisionTwo.revision()),
                "an equal revision remains a valid merge base");
        checks++;
        check(MapPipeline.requiresDurableReload(
                        Optional.empty(), Optional.empty(), revisionTwo.revision()),
                "a sibling publication makes an originally missing base reload from durable storage");
        checks++;
        check(!MapPipeline.requiresDurableReload(
                        Optional.empty(), Optional.of(revisionOne), -1L),
                "a tile with no sibling publication accepts its loaded base");
        checks++;
        check(!MapPipeline.requiresDurableReload(
                        Optional.empty(), Optional.empty(), -1L),
                "a genuinely missing first tile does not enter a reload loop");
        return checks + 1;
    }

    private static int verifyThrowingCallbacksStillReleaseAuthority() throws Exception {
        FakeStore store = new FakeStore();
        MapTileKey key = new MapTileKey(
                "profile",
                "minecraft:overworld",
                MapLayer.surface(),
                0,
                0
        );
        store.tiles.put(key, snapshot(key, 1));
        List<IOException> repositoryFailures = new ArrayList<>();
        MapTileRepository repository = new MapTileRepository(
                store,
                32L * 1024L * 1024L,
                64L * 1024L * 1024L,
                repositoryFailures::add
        );
        MapPipeline pipeline = new MapPipeline(
                1L,
                repository,
                false,
                false,
                failure -> {
                    throw new IllegalStateException("throwing diagnostics fixture", failure);
                },
                ignored -> {
                    throw new IllegalStateException("throwing retry fixture");
                }
        );
        try {
            check(pipeline.submit(chunkSnapshot()), "throwing callback fixture accepts one job");
            check(store.loadEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "throwing callback fixture captures the old disk base");
            repository.publish(snapshot(key, 2));
            check(store.saveCompleted.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "throwing callback fixture persists the newer publication");
            repository.reconfigure(0L, 64L * 1024L * 1024L);
            store.releaseLoad.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (pipeline.trackedAuthorityCount() != 0 && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            check(pipeline.trackedAuthorityCount() == 0,
                    "throwing retry and diagnostics handlers cannot leak JobAuthority");
            check(pipeline.retainedResolvedLoadBytes() == 0L,
                    "throwing callback paths leave the resolved-load budget at zero");
            check(repositoryFailures.isEmpty(),
                    "superseded callback reconciliation is not a repository I/O failure");
            return 6;
        } finally {
            store.releaseLoad.countDown();
            pipeline.close();
            repository.close();
            repository.whenDrained().get(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static int verifyPendingCaveConflictReturnsCurrentWorkToDirtySource() throws Exception {
        FakeStore store = new FakeStore();
        List<IOException> repositoryFailures = new ArrayList<>();
        MapTileRepository repository = new MapTileRepository(
                store,
                32L * 1024L * 1024L,
                64L * 1024L * 1024L,
                repositoryFailures::add
        );
        MapLayer layer = MapLayer.caveAt(32);
        MapTileKey key = new MapTileKey("profile", "minecraft:overworld", layer, 0, 0);
        MapTileSnapshot base = snapshot(key, 1);
        MapTileRepository.PublicationLease oldLease = null;
        MapPipeline pipeline = null;
        CountDownLatch oldPublisherFinished = new CountDownLatch(1);
        AtomicReference<Throwable> publisherFailure = new AtomicReference<>();
        try {
            repository.publishCaveChunk(base, 0, 0);
            check(repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == base.revision(),
                    "cave conflict fixture starts from one committed active base");

            oldLease = repository.openPublicationLease();
            MapTileSnapshot pending = applyChunk(base, 0, 0);
            store.blockCaveSaves = true;
            MapTileRepository.PublicationLease admittedLease = oldLease;
            Thread oldPublisher = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    MapTileRepository.PublicationResult result =
                            repository.publishCaveChunk(admittedLease, pending, 0, 0);
                    if (!result.accepted()) {
                        throw new AssertionError("old cave publication was not admitted");
                    }
                } catch (Throwable failure) {
                    publisherFailure.set(failure);
                } finally {
                    oldPublisherFinished.countDown();
                }
            });
            check(store.caveSaveEntered.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "old generation cave commit blocks after admission");
            check(repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == base.revision(),
                    "pending old-generation cave pixels remain hidden from the new generation");

            CountDownLatch retryObserved = new CountDownLatch(1);
            AtomicReference<ChunkMapSnapshot> retrySnapshot = new AtomicReference<>();
            pipeline = new MapPipeline(
                    7L,
                    repository,
                    false,
                    false,
                    failure -> {
                        throw new AssertionError("unexpected cave retry fixture failure", failure);
                    },
                    snapshot -> {
                        retrySnapshot.set(snapshot);
                        retryObserved.countDown();
                    }
            );
            check(pipeline.submit(chunkSnapshot(7L, layer, 1, 0)),
                    "new generation accepts a different chunk from the committed cave base");
            check(retryObserved.await(WAIT_SECONDS, TimeUnit.SECONDS),
                    "same-revision pending conflict returns the new chunk to the dirty source");
            check(pipeline.processedJobs() == 0L,
                    "a rejected cave merge is never counted as processed work");

            store.releaseCaveSave.countDown();
            check(oldPublisherFinished.await(WAIT_SECONDS, TimeUnit.SECONDS)
                            && publisherFailure.get() == null,
                    "the previously admitted cave transaction drains after generation turnover");
            oldPublisher.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            check(repository.active(key).map(MapTileSnapshot::revision).orElse(-1L) == pending.revision(),
                    "only the committed old-generation cave snapshot becomes visible authority");

            check(retrySnapshot.get() != null && pipeline.submit(retrySnapshot.get()),
                    "the dirty snapshot is accepted again after the winning cave transaction commits");
            long retryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (pipeline.processedJobs() != 1L && System.nanoTime() < retryDeadline) {
                Thread.onSpinWait();
            }
            Optional<MapTileSnapshot> merged = repository.active(key);
            check(pipeline.processedJobs() == 1L
                            && merged.map(MapTileSnapshot::revision).orElse(-1L) > pending.revision()
                            && (merged.orElseThrow().flags()[ChunkMapSnapshot.WIDTH]
                            & MapSample.FLAG_EXPLORED) != 0,
                    "dirty retry merges the new chunk on the higher committed base and is accepted");
            return 9;
        } finally {
            store.releaseCaveSave.countDown();
            if (pipeline != null) {
                pipeline.close();
            }
            if (oldLease != null) {
                oldLease.close();
            }
            repository.close();
            repository.whenDrained().get(WAIT_SECONDS, TimeUnit.SECONDS);
            check(repositoryFailures.isEmpty(), "pending cave retry fixture reports no repository I/O failures");
        }
    }

    private static ChunkMapSnapshot chunkSnapshot() {
        return chunkSnapshot(1L, MapLayer.surface(), 0, 0);
    }

    private static ChunkMapSnapshot chunkSnapshot(
            long sessionId,
            MapLayer layer,
            int chunkX,
            int chunkZ
    ) {
        int[] baseRgb = new int[ChunkMapSnapshot.PIXELS];
        int[] tintRgb = new int[ChunkMapSnapshot.PIXELS];
        short[] height = new short[ChunkMapSnapshot.PIXELS];
        byte[] waterDepth = new byte[ChunkMapSnapshot.PIXELS];
        byte[] flags = new byte[ChunkMapSnapshot.PIXELS];
        String[] biomeIds = new String[ChunkMapSnapshot.PIXELS];
        String[] blockIds = new String[ChunkMapSnapshot.PIXELS];
        Arrays.fill(baseRgb, 0x707070);
        Arrays.fill(tintRgb, 0xFFFFFF);
        Arrays.fill(height, (short) 64);
        Arrays.fill(flags, MapSample.FLAG_EXPLORED);
        Arrays.fill(biomeIds, "minecraft:plains");
        Arrays.fill(blockIds, "minecraft:stone");
        return new ChunkMapSnapshot(
                sessionId,
                "profile",
                "minecraft:overworld",
                layer,
                chunkX,
                chunkZ,
                baseRgb,
                tintRgb,
                height,
                waterDepth,
                flags,
                biomeIds,
                blockIds
        );
    }

    private static MapTileSnapshot applyChunk(MapTileSnapshot base, int chunkX, int chunkZ) {
        MapTile tile = MapTile.fromSnapshot(base);
        int startX = Math.floorMod(chunkX, 16) * ChunkMapSnapshot.WIDTH;
        int startZ = Math.floorMod(chunkZ, 16) * ChunkMapSnapshot.WIDTH;
        MapSample sample = new MapSample(
                0xFF707070,
                (short) 64,
                "minecraft:plains",
                "minecraft:stone",
                (byte) 0,
                MapSample.FLAG_EXPLORED
        );
        for (int localZ = 0; localZ < ChunkMapSnapshot.WIDTH; localZ++) {
            for (int localX = 0; localX < ChunkMapSnapshot.WIDTH; localX++) {
                tile.put(startX + localX, startZ + localZ, sample);
            }
        }
        return tile.snapshot();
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
            throw new AssertionError("Failed pipeline authority scenario: " + scenario);
        }
    }

    private static final class FakeStore implements MapTileRepository.StoreOperations {
        private final Map<MapTileKey, MapTileSnapshot> tiles = new ConcurrentHashMap<>();
        private final CountDownLatch loadEntered = new CountDownLatch(1);
        private final CountDownLatch releaseLoad = new CountDownLatch(1);
        private final CountDownLatch saveCompleted = new CountDownLatch(1);
        private final CountDownLatch caveSaveEntered = new CountDownLatch(1);
        private final CountDownLatch releaseCaveSave = new CountDownLatch(1);
        private volatile boolean blockCaveSaves;

        @Override
        public Optional<TileStore.LoadResult> load(MapTileKey key) throws IOException {
            MapTileSnapshot captured = tiles.get(key);
            loadEntered.countDown();
            try {
                if (!releaseLoad.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("Timed out waiting to release pipeline authority load");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Pipeline authority load interrupted", interrupted);
            }
            return Optional.ofNullable(captured).map(tile -> new TileStore.LoadResult(tile, false));
        }

        @Override
        public void save(MapTileSnapshot tile) {
            tiles.put(tile.key(), tile);
            saveCompleted.countDown();
        }

        @Override
        public TileStore.CaveSaveResult saveCaveChunk(
                MapTileSnapshot tile,
                int chunkX,
                int chunkZ
        ) throws IOException {
            if (blockCaveSaves) {
                caveSaveEntered.countDown();
                try {
                    if (!releaseCaveSave.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                        throw new IOException("Timed out waiting to release cave save");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Cave save interrupted", interrupted);
                }
            }
            CaveLayerRetention retention = CaveLayerRetention.empty(CaveLayerRetention.Key.from(tile.key()))
                    .touch(chunkX, chunkZ, tile.key().layer().index())
                    .retention();
            MapTileSnapshot saved = retention.mask(tile);
            tiles.put(saved.key(), saved);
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
    }
}
