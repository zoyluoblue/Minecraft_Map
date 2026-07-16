package com.zoyluo.minecraftmap.verification;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.cache.WeightedLruCache;
import com.zoyluo.minecraftmap.client.screen.CoordinateManagerScreenLayoutVerification;
import com.zoyluo.minecraftmap.client.teleport.WaypointTeleportControllerVerification;
import com.zoyluo.minecraftmap.capture.DirtyChunkQueue;
import com.zoyluo.minecraftmap.input.ShortcutBindingsVerification;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTile;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.persistence.AtomicFileWriterVerification;
import com.zoyluo.minecraftmap.persistence.BoundedFileReader;
import com.zoyluo.minecraftmap.persistence.TileCodec;
import com.zoyluo.minecraftmap.persistence.DiskTileBudget;
import com.zoyluo.minecraftmap.persistence.TileStore;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;
import com.zoyluo.minecraftmap.pipeline.CoalescingWorkQueue;
import com.zoyluo.minecraftmap.pipeline.MapTileRepository;
import com.zoyluo.minecraftmap.pipeline.MapTileRepositoryConcurrencyVerification;
import com.zoyluo.minecraftmap.pipeline.MapPipelineAuthorityVerification;
import com.zoyluo.minecraftmap.pipeline.ResolvedLoadBudgetVerification;
import com.zoyluo.minecraftmap.radar.RadarClassificationVerification;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class CoreVerificationMain {
    private CoreVerificationMain() {
    }

    public static void main(String[] args) throws Exception {
        verifyLayerBoundaries();
        verifyNegativeTileCoordinates();
        verifyTileRoundTrip();
        verifyTileSnapshotImmutability();
        verifyBackupRecovery();
        verifyMissingPrimaryRecovery();
        verifyWeightedLru();
        verifyLayerSpecificDirtyQueue();
        verifyDirtyQueueOverflowReconciliation();
        verifyCoalescingQueueDrain();
        verifySequenceAwareCoalescing();
        verifyDiskEvictionOrder();
        verifyPersistentPerChunkCaveLayerLimit();
        verifyRepositoryCaveRetentionTransaction();
        verifyRepositoryCloseDrainsAcceptedWrites();
        verifyLegacyCaveLayerDiscovery();
        verifyLegacyCaveDiscoveryScanLimit();
        AtomicFileWriterVerification.verifyAtomicMoveFallback();
        verifyUnknownCaveRetentionSchemaStopsWriting();
        verifyCaveTransactionPreflightsFutureTileCopies();
        verifyUnknownTileSchemaStopsReadingAndWriting();
        verifyBoundedNoFollowReads();
        int repositoryConcurrencyChecks = MapTileRepositoryConcurrencyVerification.verify();
        int pipelineAuthorityChecks = MapPipelineAuthorityVerification.verify();
        int resolvedBudgetChecks = ResolvedLoadBudgetVerification.verify();
        int shortcutBindingChecks = ShortcutBindingsVerification.verify();
        int coordinateLayoutChecks = CoordinateManagerScreenLayoutVerification.verify();
        int teleportSafetyChecks = WaypointTeleportControllerVerification.verify();
        RadarClassificationVerification.verify();
        System.out.println("Minecraft Map core verification: PASS (23 scenarios, "
                + repositoryConcurrencyChecks + " repository concurrency checks, "
                + pipelineAuthorityChecks + " pipeline authority checks, "
                + resolvedBudgetChecks + " resolved-load budget checks, "
                + shortcutBindingChecks + " shortcut binding checks, "
                + coordinateLayoutChecks + " coordinate-layout checks, "
                + teleportSafetyChecks + " teleport-safety checks)");
    }

    private static void verifyLayerBoundaries() {
        expect(MapLayer.caveAt(0).index() == 0, "Y=0 layer");
        expect(MapLayer.caveAt(15).index() == 0, "Y=15 layer");
        expect(MapLayer.caveAt(16).index() == 1, "Y=16 layer");
        expect(MapLayer.caveAt(-1).index() == -1, "Y=-1 layer");
        expect(MapLayer.caveAt(-16).index() == -1, "Y=-16 layer");
        expect(MapLayer.caveAt(-17).index() == -2, "Y=-17 layer");
    }

    private static void verifyNegativeTileCoordinates() {
        MapTileKey key = MapTileKey.forBlock("profile", "minecraft:overworld", MapLayer.surface(), -1, -257);
        expect(key.tileX() == -1, "negative X tile");
        expect(key.tileZ() == -2, "negative Z tile");
        expect(key.localX(-1) == 255, "negative local X");
        expect(key.localZ(-257) == 255, "negative local Z");
    }

    private static void verifyTileRoundTrip() throws Exception {
        MapTileKey key = new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), 3, -4);
        MapTile tile = new MapTile(key);
        tile.put(12, 34, sample(0xFF336699, 77, "minecraft:plains", "minecraft:grass_block"));
        TileCodec codec = new TileCodec();
        MapTileSnapshot decoded = codec.decode(codec.encode(tile.snapshot()));
        expect(decoded.key().equals(key), "round-trip key");
        expect(decoded.revision() == 1, "round-trip revision");
        MapSample sample = decoded.sample(12, 34);
        expect(sample.argb() == 0xFF336699, "round-trip ARGB");
        expect(sample.height() == 77, "round-trip height");
        expect(sample.biomeId().equals("minecraft:plains"), "round-trip biome");
        expect(sample.blockId().equals("minecraft:grass_block"), "round-trip block");
    }

    private static void verifyBackupRecovery() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-tile-store-");
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            MapTileKey key = new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), 0, 0);
            MapTile tile = new MapTile(key);
            tile.put(0, 0, sample(0xFF111111, 1, "minecraft:plains", "minecraft:stone"));
            store.save(tile.snapshot());
            tile.put(0, 0, sample(0xFF222222, 2, "minecraft:plains", "minecraft:dirt"));
            store.save(tile.snapshot());

            Files.write(store.pathFor(key), new byte[]{1, 2, 3, 4});
            TileStore.LoadResult recovered = store.load(key).orElseThrow();
            expect(recovered.recoveredFromBackup(), "backup recovery flag");
            expect(recovered.tile().revision() == 1, "backup revision");
            expect(recovered.tile().sample(0, 0).blockId().equals("minecraft:stone"), "backup data");
            expect(Files.list(store.pathFor(key).getParent())
                    .anyMatch(path -> path.getFileName().toString().contains(".corrupt-")), "corrupt file preserved");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyTileSnapshotImmutability() {
        MapTileKey key = new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), 0, 0);
        MapTile tile = new MapTile(key);
        tile.put(4, 5, sample(0xFFAABBCC, 64, "minecraft:forest", "minecraft:grass_block"));
        MapTileSnapshot snapshot = tile.snapshot();
        int[] leakedArgb = snapshot.argb();
        byte[] leakedFlags = snapshot.flags();
        int index = 5 * MapConstants.TILE_SIZE + 4;
        leakedArgb[index] = 0;
        leakedFlags[index] = 0;
        expect(snapshot.argbAt(4, 5) == 0xFFAABBCC, "tile ARGB accessor is defensive");
        expect(snapshot.exploredAt(4, 5), "tile flags accessor is defensive");
    }

    private static void verifyWeightedLru() {
        WeightedLruCache<String, String> cache = new WeightedLruCache<>(5, String::length);
        expect(cache.put("a", "aaa").isEmpty(), "first insert");
        expect(cache.put("b", "bb").isEmpty(), "second insert");
        cache.get("a");
        List<String> evicted = cache.put("c", "cc");
        expect(evicted.equals(List.of("bb")), "least recently used eviction");
        expect(cache.currentWeight() == 5, "weight accounting");
        expect(cache.setMaximumWeight(2).equals(List.of("aaa")),
                "runtime budget reduction evicts the oldest weighted entry");
        expect(cache.currentWeight() == 2 && cache.size() == 1,
                "runtime budget reduction updates weight accounting");
        expect(cache.get("c").isPresent(), "runtime budget reduction retains the fitting entry");
    }

    private static void verifyMissingPrimaryRecovery() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-missing-primary-");
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            MapTileKey key = new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), 1, 1);
            MapTile tile = new MapTile(key);
            tile.put(1, 1, sample(0xFF101010, 10, "minecraft:plains", "minecraft:stone"));
            store.save(tile.snapshot());
            tile.put(1, 1, sample(0xFF202020, 20, "minecraft:plains", "minecraft:dirt"));
            store.save(tile.snapshot());
            Files.delete(store.pathFor(key));

            TileStore.LoadResult recovered = store.load(key).orElseThrow();
            expect(recovered.recoveredFromBackup(), "missing-primary recovery flag");
            expect(recovered.tile().revision() == 1L, "missing-primary backup revision");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyCoalescingQueueDrain() throws Exception {
        record Job(String key, int revision) {
        }
        CoalescingWorkQueue<String, Job> queue = new CoalescingWorkQueue<>(2, Job::key);
        queue.offer(new Job("a", 1));
        queue.offer(new Job("b", 1));
        queue.offer(new Job("a", 2));
        CoalescingWorkQueue.OfferResult<Job> overflow = queue.offerTracked(new Job("c", 1));
        expect(!overflow.accepted() && overflow.evicted().isEmpty(),
                "full queue rejects new distinct work instead of losing accepted work");
        queue.finish();
        expect(queue.take().orElseThrow().equals(new Job("b", 1)), "older accepted job retained");
        expect(queue.take().orElseThrow().equals(new Job("a", 2)), "coalesced newest job retained");
        expect(queue.take().isEmpty(), "finished queue terminates after drain");
    }

    private static void verifySequenceAwareCoalescing() throws Exception {
        record Job(String key, int sequence) {
        }
        CoalescingWorkQueue<String, Job> queue = new CoalescingWorkQueue<>(2, Job::key);
        queue.offer(new Job("chunk", 2));
        CoalescingWorkQueue.OfferResult<Job> stale = queue.offerTracked(
                new Job("chunk", 1),
                (existing, incoming) -> incoming.sequence() >= existing.sequence()
        );
        expect(!stale.accepted() && stale.evicted().isEmpty(),
                "an older async continuation cannot replace newer same-key work");
        expect(queue.take().orElseThrow().sequence() == 2,
                "sequence-aware coalescing retains the newest accepted job");
        queue.close();

        CoalescingWorkQueue<String, Job> saturated = new CoalescingWorkQueue<>(1, Job::key);
        saturated.offer(new Job("first", 1));
        long started = System.nanoTime();
        CoalescingWorkQueue.OfferResult<Job> full = saturated.offerTracked(
                new Job("second", 1),
                (existing, incoming) -> true
        );
        expect(!full.accepted() && System.nanoTime() - started < 100_000_000L,
                "async continuation admission never waits for its sole consumer to free capacity");
        saturated.close();

        CoalescingWorkQueue<String, Job> cleared = new CoalescingWorkQueue<>(1, Job::key);
        cleared.offer(new Job("first", 1));
        CountDownLatch producerStarted = new CountDownLatch(1);
        AtomicReference<CoalescingWorkQueue.OfferResult<Job>> admitted = new AtomicReference<>();
        AtomicReference<Throwable> producerFailure = new AtomicReference<>();
        Thread producer = Thread.ofPlatform().daemon(true).start(() -> {
            producerStarted.countDown();
            try {
                admitted.set(cleared.putTracked(new Job("second", 1)));
            } catch (Throwable failure) {
                producerFailure.set(failure);
            }
        });
        expect(producerStarted.await(1L, TimeUnit.SECONDS), "blocking producer starts");
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1L);
        while (producer.getState() != Thread.State.WAITING && System.nanoTime() < waitDeadline) {
            Thread.onSpinWait();
        }
        expect(producer.getState() == Thread.State.WAITING, "producer waits on the full queue");
        cleared.clear();
        producer.join(TimeUnit.SECONDS.toMillis(1L));
        expect(!producer.isAlive() && producerFailure.get() == null
                        && admitted.get() != null && admitted.get().accepted(),
                "clear wakes a producer after releasing capacity");
        cleared.close();
    }

    private static void verifyLayerSpecificDirtyQueue() {
        DirtyChunkQueue queue = new DirtyChunkQueue(16);
        MapLayer surface = MapLayer.surface();
        MapLayer cave = MapLayer.caveAt(31);
        queue.offer(-3, 7, surface);
        queue.offer(-3, 7, cave);
        queue.offer(-3, 7, surface);
        expect(queue.size() == 2, "surface and cave dirty work coexist for one chunk");
        expect(queue.coalesced() == 1L, "same chunk and layer coalesce to the newest signal");
        expect(queue.poll().orElseThrow().layer().equals(cave), "distinct cave work remains queued");
        expect(queue.poll().orElseThrow().layer().equals(surface), "refreshed surface work moves newest");
    }

    private static void verifyDirtyQueueOverflowReconciliation() {
        DirtyChunkQueue queue = new DirtyChunkQueue(16);
        for (int index = 0; index < 16; index++) {
            expect(queue.offer(index, 0, MapLayer.surface()), "bounded dirty work is accepted before capacity");
        }
        expect(!queue.offer(16, 0, MapLayer.surface()), "new distinct work is rejected at capacity");
        expect(queue.size() == 16 && queue.dropped() == 1L,
                "overflow keeps all previously accepted dirty work");
        expect(queue.poll().orElseThrow().chunkX() == 0,
                "overflow never evicts the oldest accepted dirty chunk");
        expect(queue.consumeReconciliationRequest() && !queue.consumeReconciliationRequest(),
                "overflow requests exactly one bounded loaded-chunk reconciliation pass");
    }

    private static void verifyDiskEvictionOrder() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-disk-budget-");
        try {
            Path lod = sparseFile(directory.resolve("surface/lod-1/0_0.lod"), 5L * 1024L * 1024L, 1L);
            Path cave = sparseFile(directory.resolve("cave_-1/0_0.mmt"), 5L * 1024L * 1024L, 2L);
            Path surfaceA = sparseFile(directory.resolve("surface/0_0.mmt"), 5L * 1024L * 1024L, 3L);
            Path surfaceB = sparseFile(directory.resolve("surface/1_0.mmt"), 5L * 1024L * 1024L, 4L);

            DiskTileBudget.enforce(directory, 16L * 1024L * 1024L);
            expect(!Files.exists(lod), "LOD evicted before base tiles");
            expect(Files.exists(cave) && Files.exists(surfaceA) && Files.exists(surfaceB), "non-LOD retained first");

            Path surfaceC = sparseFile(directory.resolve("surface/2_0.mmt"), 5L * 1024L * 1024L, 5L);
            DiskTileBudget.enforce(directory, 16L * 1024L * 1024L);
            expect(!Files.exists(cave), "cave evicted before surface");
            expect(Files.exists(surfaceA) && Files.exists(surfaceB) && Files.exists(surfaceC), "surface retained second");

            Path surfaceD = sparseFile(directory.resolve("surface/3_0.mmt"), 5L * 1024L * 1024L, 6L);
            DiskTileBudget.enforce(directory, 16L * 1024L * 1024L);
            expect(!Files.exists(surfaceA), "oldest surface evicted last");
            expect(Files.exists(surfaceB) && Files.exists(surfaceC) && Files.exists(surfaceD), "newer surfaces retained");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyPersistentPerChunkCaveLayerLimit() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-retention-");
        int chunkX = -1;
        int chunkZ = -17;
        int neighborChunkX = -2;
        int tileX = Math.floorDiv(chunkX, 16);
        int tileZ = Math.floorDiv(chunkZ, 16);
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            MapTileKey layerZeroKey = caveKey(0, tileX, tileZ);
            MapTile layerZero = new MapTile(layerZeroKey);
            putChunkPixel(layerZero, chunkX, chunkZ, 0xFF101010);
            store.saveCaveChunk(layerZero.snapshot(), chunkX, chunkZ);

            MapTile withNeighbor = MapTile.fromSnapshot(store.load(layerZeroKey).orElseThrow().tile());
            putChunkPixel(withNeighbor, neighborChunkX, chunkZ, 0xFF202020);
            store.saveCaveChunk(withNeighbor.snapshot(), neighborChunkX, chunkZ);

            for (int layer = 1; layer <= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                MapTile cave = new MapTile(caveKey(layer, tileX, tileZ));
                putChunkPixel(cave, chunkX, chunkZ, 0xFF000000 | layer);
                store.saveCaveChunk(cave.snapshot(), chunkX, chunkZ);
            }

            TileStore restarted = new TileStore(directory, new TileCodec());
            int visibleLayers = 0;
            for (int layer = 0; layer <= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                MapTileSnapshot loaded = restarted.load(caveKey(layer, tileX, tileZ)).orElseThrow().tile();
                if (chunkPixelExplored(loaded, chunkX, chunkZ)) {
                    visibleLayers++;
                }
            }
            expect(visibleLayers == MapConstants.MAX_CAVE_LAYERS_PER_CHUNK,
                    "cave layer limit survives TileStore restart");
            MapTileSnapshot evictedLayer = restarted.load(layerZeroKey).orElseThrow().tile();
            expect(!chunkPixelExplored(evictedLayer, chunkX, chunkZ),
                    "oldest cave layer is cleared for the evicted chunk");
            expect(chunkPixelExplored(evictedLayer, neighborChunkX, chunkZ),
                    "cave eviction is scoped to one 16x16 chunk region");

            MapTile staleLayer = MapTile.fromSnapshot(evictedLayer);
            putChunkPixel(staleLayer, chunkX, chunkZ, 0xFF303030);
            restarted.save(staleLayer.snapshot());
            TileStore afterStaleWrite = new TileStore(directory, new TileCodec());
            MapTileSnapshot maskedStale = afterStaleWrite.load(layerZeroKey).orElseThrow().tile();
            expect(!chunkPixelExplored(maskedStale, chunkX, chunkZ),
                    "persistent retention masks a stale evicted-layer write");
            expect(chunkPixelExplored(maskedStale, neighborChunkX, chunkZ),
                    "stale-write masking preserves other chunks in the same tile");

            MapTile refreshedLayerFour = MapTile.fromSnapshot(
                    afterStaleWrite.load(caveKey(4, tileX, tileZ)).orElseThrow().tile()
            );
            putChunkPixel(refreshedLayerFour, chunkX, chunkZ, 0xFF404040);
            afterStaleWrite.saveCaveChunk(refreshedLayerFour.snapshot(), chunkX, chunkZ);
            MapTile layerNine = new MapTile(caveKey(9, tileX, tileZ));
            putChunkPixel(layerNine, chunkX, chunkZ, 0xFF909090);
            afterStaleWrite.saveCaveChunk(layerNine.snapshot(), chunkX, chunkZ);

            TileStore afterLruTouch = new TileStore(directory, new TileCodec());
            expect(!storedChunkExplored(afterLruTouch, caveKey(1, tileX, tileZ), chunkX, chunkZ),
                    "touching a retained layer moves it behind the oldest LRU entry");
            expect(chunkPixelExplored(
                            afterLruTouch.load(caveKey(4, tileX, tileZ)).orElseThrow().tile(),
                            chunkX,
                            chunkZ
                    ),
                    "recently touched cave layer remains retained");
            expect(chunkPixelExplored(
                            afterLruTouch.load(caveKey(9, tileX, tileZ)).orElseThrow().tile(),
                            chunkX,
                            chunkZ
                    ),
                    "new cave layer enters the bounded LRU");

            Path retentionPath = afterLruTouch.pathFor(caveKey(9, tileX, tileZ))
                    .getParent()
                    .getParent()
                    .resolve("cave-retention")
                    .resolve(tileX + "_" + tileZ + ".mcr");
            Files.write(retentionPath, new byte[]{1, 2, 3, 4});
            TileStore afterRetentionCorruption = new TileStore(directory, new TileCodec());
            TileStore.LoadResult recoveredRetention = afterRetentionCorruption
                    .load(caveKey(4, tileX, tileZ))
                    .orElseThrow();
            expect(recoveredRetention.recoveredFromBackup(),
                    "corrupt cave retention metadata recovers from its latest valid backup");
            try (var files = Files.list(retentionPath.getParent())) {
                expect(files.anyMatch(path -> path.getFileName().toString().contains(".corrupt-")),
                        "corrupt cave retention metadata is quarantined");
            }
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyRepositoryCaveRetentionTransaction() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-repository-");
        int chunkX = 3;
        int chunkZ = 4;
        List<Exception> failures = new java.util.ArrayList<>();
        try (MapTileRepository repository = new MapTileRepository(
                new TileStore(directory, new TileCodec()),
                32L * 1024L * 1024L,
                64L * 1024L * 1024L,
                failures::add
        )) {
            expect(repository.activeBudgetBytes() + repository.writeQueueBudgetBytes()
                            + 12L * 1024L * 1024L == 32L * 1024L * 1024L,
                    "configured memory budget reserves bounded render/LOD memory");
            for (int layer = 0; layer <= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                MapTile cave = new MapTile(caveKey(layer, 0, 0));
                putChunkPixel(cave, chunkX, chunkZ, 0xFF505000 | layer);
                repository.publishCaveChunk(cave.snapshot(), chunkX, chunkZ);
            }
            expect(failures.isEmpty(), "repository cave transactions report no I/O failures");
            expect(repository.queuedSaves() == 0, "synchronous cave transaction drains its writer work");
            expect(repository.active(caveKey(0, 0, 0))
                            .map(tile -> !chunkPixelExplored(tile, chunkX, chunkZ))
                            .orElse(false),
                    "repository clears the evicted cave region in active memory");
            for (int layer = 1; layer <= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                int retainedLayer = layer;
                expect(repository.active(caveKey(retainedLayer, 0, 0))
                                .map(tile -> chunkPixelExplored(tile, chunkX, chunkZ))
                                .orElse(false),
                        "repository retains active cave layer " + retainedLayer);
            }
            repository.reconfigure(0L, 64L * 1024L * 1024L);
            expect(repository.activeTileCount() == 0 && repository.activeBytes() == 0L,
                    "repository applies a smaller active-cache budget without replacement");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyRepositoryCloseDrainsAcceptedWrites() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-repository-close-");
        List<Exception> failures = new java.util.ArrayList<>();
        TileStore store = new TileStore(directory, new TileCodec());
        MapTileRepository repository = new MapTileRepository(
                store,
                32L * 1024L * 1024L,
                64L * 1024L * 1024L,
                failures::add
        );
        try {
            for (int tileX = 0; tileX < 40; tileX++) {
                MapTileKey key = new MapTileKey(
                        "profile",
                        "minecraft:overworld",
                        MapLayer.surface(),
                        tileX,
                        0
                );
                MapTile tile = new MapTile(key);
                tile.put(0, 0, sample(0xFF303030 | tileX, 64, "minecraft:plains", "minecraft:stone"));
                repository.publish(tile.snapshot());
            }
            repository.close();
            repository.whenDrained().get(10L, TimeUnit.SECONDS);
            expect(failures.isEmpty(), "repository close drains without I/O failures");
            for (int tileX = 0; tileX < 40; tileX++) {
                MapTileKey key = new MapTileKey(
                        "profile",
                        "minecraft:overworld",
                        MapLayer.surface(),
                        tileX,
                        0
                );
                expect(store.load(key).isPresent(), "repository close preserves accepted tile " + tileX);
            }
        } finally {
            repository.close();
            deleteTree(directory);
        }
    }

    private static void verifyLegacyCaveLayerDiscovery() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-discovery-");
        int chunkX = 0;
        int chunkZ = 0;
        int legacyLayerCount = 256;
        try {
            TileStore legacyWriter = new TileStore(directory, new TileCodec());
            for (int layer = 0; layer < legacyLayerCount; layer++) {
                MapTile cave = new MapTile(caveKey(layer, 0, 0));
                putChunkPixel(cave, chunkX, chunkZ, 0xFF606000 | layer);
                legacyWriter.save(cave.snapshot());
                Files.setLastModifiedTime(
                        legacyWriter.pathFor(cave.key()),
                        FileTime.fromMillis(layer + 1L)
                );
            }
            Path dimensionDirectory = legacyWriter.pathFor(caveKey(0, 0, 0)).getParent().getParent();
            for (int entry = 0; entry < 16; entry++) {
                Files.writeString(dimensionDirectory.resolve("unrelated-" + entry + ".tmp"), "ignored");
                Files.createDirectory(dimensionDirectory.resolve("cave_invalid_" + entry));
            }

            TileStore migrating = new TileStore(directory, new TileCodec());
            int visible = 0;
            for (int layer = 0; layer < legacyLayerCount; layer++) {
                if (storedChunkExplored(migrating, caveKey(layer, 0, 0), chunkX, chunkZ)) {
                    visible++;
                }
            }
            expect(visible == MapConstants.MAX_CAVE_LAYERS_PER_CHUNK,
                    "legacy cave files are discovered into a bounded per-chunk view");
            expect(!storedChunkExplored(migrating, caveKey(0, 0, 0), chunkX, chunkZ),
                    "streaming legacy discovery drops old layers by file recency");
            expect(storedChunkExplored(
                            migrating,
                            caveKey(legacyLayerCount - 1, 0, 0),
                            chunkX,
                            chunkZ
                    ),
                    "streaming legacy discovery retains the newest layer among many files");

            MapTile nextLayer = new MapTile(caveKey(legacyLayerCount, 0, 0));
            putChunkPixel(nextLayer, chunkX, chunkZ, 0xFF606000 | legacyLayerCount);
            migrating.saveCaveChunk(nextLayer.snapshot(), chunkX, chunkZ);
            TileStore persistedMigration = new TileStore(directory, new TileCodec());
            expect(!storedChunkExplored(
                            persistedMigration,
                            caveKey(legacyLayerCount - MapConstants.MAX_CAVE_LAYERS_PER_CHUNK, 0, 0),
                            chunkX,
                            chunkZ
                    ),
                    "first post-migration cave write persists the discovered LRU before advancing it");
            expect(chunkPixelExplored(
                            persistedMigration.load(caveKey(legacyLayerCount, 0, 0)).orElseThrow().tile(),
                            chunkX,
                            chunkZ
                    ),
                    "post-migration cave layer is retained after restart");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyLegacyCaveDiscoveryScanLimit() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-scan-limit-");
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            Path dimensionDirectory = store.pathFor(caveKey(0, 0, 0)).getParent().getParent();
            Files.createDirectories(dimensionDirectory);
            for (int entry = 0; entry <= 1_024; entry++) {
                Files.createDirectory(dimensionDirectory.resolve("unrelated-" + entry));
            }

            boolean rejected = false;
            try {
                store.load(caveKey(0, 0, 0));
            } catch (java.io.IOException expected) {
                rejected = expected.getMessage() != null
                        && expected.getMessage().contains("exceeded the safety limit of 1024 directory entries");
            }
            expect(rejected, "legacy discovery bounds total directory enumeration including unrelated entries");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyUnknownCaveRetentionSchemaStopsWriting() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-schema-");
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            MapTile first = new MapTile(caveKey(0, 0, 0));
            putChunkPixel(first, 0, 0, 0xFF707070);
            store.saveCaveChunk(first.snapshot(), 0, 0);
            MapTile refreshed = MapTile.fromSnapshot(store.load(first.key()).orElseThrow().tile());
            putChunkPixel(refreshed, 0, 0, 0xFF707071);
            store.saveCaveChunk(refreshed.snapshot(), 0, 0);

            Path retentionPath = store.pathFor(first.key())
                    .getParent()
                    .getParent()
                    .resolve("cave-retention/0_0.mcr");
            Path retentionBackup = retentionPath.resolveSibling(retentionPath.getFileName() + ".bak");
            byte[] supportedBackup = Files.readAllBytes(retentionBackup);
            byte[] unsupported = Files.readAllBytes(retentionPath);
            unsupported[4] = 0;
            unsupported[5] = 0;
            unsupported[6] = 0;
            unsupported[7] = 2;
            Files.write(retentionPath, unsupported);

            TileStore oldReader = new TileStore(directory, new TileCodec());
            MapTile next = new MapTile(caveKey(1, 0, 0));
            putChunkPixel(next, 0, 0, 0xFF717171);
            boolean rejected = false;
            try {
                oldReader.saveCaveChunk(next.snapshot(), 0, 0);
            } catch (java.io.IOException expected) {
                rejected = true;
            }
            expect(rejected, "unknown cave retention schema stops an older writer");
            expect(Arrays.equals(unsupported, Files.readAllBytes(retentionPath)),
                    "unknown cave retention metadata is not overwritten");
            expect(Arrays.equals(supportedBackup, Files.readAllBytes(retentionBackup)),
                    "unknown cave retention primary does not fall back to or replace an older backup");
            expect(!Files.exists(oldReader.pathFor(next.key())),
                    "rejected cave retention schema prevents the new tile write");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyCaveTransactionPreflightsFutureTileCopies() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-future-tile-transaction-");
        int chunkX = 0;
        int chunkZ = 0;
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            for (int layer = 0; layer < MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                MapTile retained = new MapTile(caveKey(layer, 0, 0));
                putChunkPixel(retained, chunkX, chunkZ, 0xFF909000 | layer);
                store.saveCaveChunk(retained.snapshot(), chunkX, chunkZ);
            }

            MapTileKey victimKey = caveKey(0, 0, 0);
            Path victimPrimary = store.pathFor(victimKey);
            Path victimBackup = victimPrimary.resolveSibling(victimPrimary.getFileName() + ".bak");
            Path retentionPrimary = victimPrimary
                    .getParent()
                    .getParent()
                    .resolve("cave-retention/0_0.mcr");
            Path retentionBackup = retentionPrimary.resolveSibling(retentionPrimary.getFileName() + ".bak");

            MapTile layerEight = new MapTile(caveKey(8, 0, 0));
            putChunkPixel(layerEight, chunkX, chunkZ, 0xFF909008);
            store.save(layerEight.snapshot());
            putChunkPixel(layerEight, chunkX, chunkZ, 0xFF919108);
            store.save(layerEight.snapshot());
            Path incomingPrimary = store.pathFor(layerEight.key());
            Path incomingBackup = incomingPrimary.resolveSibling(incomingPrimary.getFileName() + ".bak");
            byte[] supportedIncomingBackup = Files.readAllBytes(incomingBackup);
            byte[] futureIncomingBackup = withSchemaVersion(supportedIncomingBackup, 2);
            Files.write(incomingBackup, futureIncomingBackup);

            byte[] retentionPrimaryBeforeIncoming = Files.readAllBytes(retentionPrimary);
            byte[] retentionBackupBeforeIncoming = Files.readAllBytes(retentionBackup);
            byte[] incomingPrimaryBefore = Files.readAllBytes(incomingPrimary);
            byte[] victimPrimaryBeforeIncoming = Files.readAllBytes(victimPrimary);
            expect(!Files.exists(victimBackup), "initial oldest retained layer has no backup copy");

            boolean incomingRejected = false;
            try {
                store.saveCaveChunk(layerEight.snapshot(), chunkX, chunkZ);
            } catch (UnsupportedDataVersionException expected) {
                incomingRejected = true;
            }
            expect(incomingRejected,
                    "future-schema layer 8 backup is rejected before advancing retention for layers 0..7");
            expect(Arrays.equals(retentionPrimaryBeforeIncoming, Files.readAllBytes(retentionPrimary))
                            && Arrays.equals(retentionBackupBeforeIncoming, Files.readAllBytes(retentionBackup)),
                    "future incoming layer leaves retention primary and backup byte-for-byte unchanged");
            expect(Arrays.equals(incomingPrimaryBefore, Files.readAllBytes(incomingPrimary))
                            && Arrays.equals(futureIncomingBackup, Files.readAllBytes(incomingBackup)),
                    "future incoming layer primary and backup remain byte-for-byte unchanged");
            expect(Arrays.equals(victimPrimaryBeforeIncoming, Files.readAllBytes(victimPrimary))
                            && !Files.exists(victimBackup),
                    "future incoming layer leaves the potential victim unchanged");

            Files.write(incomingBackup, supportedIncomingBackup);
            MapTileSnapshot victimSnapshot = store.load(victimKey).orElseThrow().tile();
            store.save(victimSnapshot);
            byte[] supportedVictimBackup = Files.readAllBytes(victimBackup);
            byte[] futureVictimBackup = withSchemaVersion(supportedVictimBackup, 2);
            Files.write(victimBackup, futureVictimBackup);

            byte[] retentionPrimaryBeforeVictim = Files.readAllBytes(retentionPrimary);
            byte[] retentionBackupBeforeVictim = Files.readAllBytes(retentionBackup);
            byte[] incomingPrimaryBeforeVictim = Files.readAllBytes(incomingPrimary);
            byte[] incomingBackupBeforeVictim = Files.readAllBytes(incomingBackup);
            byte[] victimPrimaryBeforeVictim = Files.readAllBytes(victimPrimary);

            boolean victimRejected = false;
            try {
                store.saveCaveChunk(layerEight.snapshot(), chunkX, chunkZ);
            } catch (UnsupportedDataVersionException expected) {
                victimRejected = true;
            }
            expect(victimRejected,
                    "future-schema victim backup is rejected before layer 8 evicts layer 0");
            expect(Arrays.equals(retentionPrimaryBeforeVictim, Files.readAllBytes(retentionPrimary))
                            && Arrays.equals(retentionBackupBeforeVictim, Files.readAllBytes(retentionBackup)),
                    "future victim leaves retention primary and backup byte-for-byte unchanged");
            expect(Arrays.equals(incomingPrimaryBeforeVictim, Files.readAllBytes(incomingPrimary))
                            && Arrays.equals(incomingBackupBeforeVictim, Files.readAllBytes(incomingBackup)),
                    "future victim leaves incoming layer primary and backup byte-for-byte unchanged");
            expect(Arrays.equals(victimPrimaryBeforeVictim, Files.readAllBytes(victimPrimary))
                            && Arrays.equals(futureVictimBackup, Files.readAllBytes(victimBackup)),
                    "future victim primary and backup remain byte-for-byte unchanged");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyUnknownTileSchemaStopsReadingAndWriting() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-tile-schema-");
        try {
            TileStore store = new TileStore(directory, new TileCodec());
            MapTileKey key = new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), 2, -3);
            MapTile first = new MapTile(key);
            first.put(0, 0, sample(0xFF808080, 64, "minecraft:plains", "minecraft:stone"));
            store.save(first.snapshot());
            first.put(1, 0, sample(0xFF818181, 65, "minecraft:plains", "minecraft:dirt"));
            store.save(first.snapshot());

            Path primary = store.pathFor(key);
            Path backup = primary.resolveSibling(primary.getFileName() + ".bak");
            byte[] unsupported = Files.readAllBytes(primary);
            unsupported[4] = 0;
            unsupported[5] = 0;
            unsupported[6] = 0;
            unsupported[7] = 2;
            Files.write(primary, unsupported);
            byte[] backupBefore = Files.readAllBytes(backup);

            boolean readRejected = false;
            try {
                new TileStore(directory, new TileCodec()).load(key);
            } catch (UnsupportedDataVersionException expected) {
                readRejected = true;
            }
            expect(readRejected, "unknown tile schema blocks an older reader even with a valid backup");

            MapTile replacement = new MapTile(key);
            replacement.put(2, 0, sample(0xFF828282, 66, "minecraft:plains", "minecraft:grass_block"));
            boolean writeRejected = false;
            try {
                new TileStore(directory, new TileCodec()).save(replacement.snapshot());
            } catch (UnsupportedDataVersionException expected) {
                writeRejected = true;
            }
            expect(writeRejected, "unknown tile schema blocks an older writer");
            expect(Arrays.equals(unsupported, Files.readAllBytes(primary)),
                    "unknown tile primary remains byte-for-byte unchanged");
            expect(Arrays.equals(backupBefore, Files.readAllBytes(backup)),
                    "unknown tile backup remains byte-for-byte unchanged");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyBoundedNoFollowReads() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-bounded-read-");
        try {
            Path regular = directory.resolve("regular.bin");
            byte[] expected = new byte[]{1, 2, 3, 4};
            Files.write(regular, expected);
            expect(Arrays.equals(expected, BoundedFileReader.read(regular, expected.length)),
                    "bounded reader returns an exact regular-file snapshot");

            Path oversized = sparseFile(directory.resolve("oversized.bin"), 4L * 1024L * 1024L + 25L, 1L);
            boolean oversizedRejected = false;
            try {
                BoundedFileReader.read(oversized, 4 * 1024 * 1024 + 24);
            } catch (java.io.IOException expectedFailure) {
                oversizedRejected = true;
            }
            expect(oversizedRejected, "bounded reader rejects a tile larger than 4 MiB plus its header");

            Path symbolicLink = directory.resolve("linked.bin");
            try {
                Files.createSymbolicLink(symbolicLink, regular.getFileName());
                boolean symbolicLinkRejected = false;
                try {
                    BoundedFileReader.read(symbolicLink, expected.length);
                } catch (java.io.IOException expectedFailure) {
                    symbolicLinkRejected = true;
                }
                expect(symbolicLinkRejected, "bounded reader never follows the final symbolic link");
            } catch (UnsupportedOperationException | java.io.IOException unavailable) {
                // Windows without symbolic-link privileges cannot exercise this portable guard.
            }
        } finally {
            deleteTree(directory);
        }
    }

    private static MapTileKey caveKey(int layer, int tileX, int tileZ) {
        return new MapTileKey(
                "profile",
                "minecraft:overworld",
                new MapLayer(MapLayer.Kind.CAVE, layer),
                tileX,
                tileZ
        );
    }

    private static void putChunkPixel(MapTile tile, int chunkX, int chunkZ, int argb) {
        int localX = Math.floorMod(chunkX, 16) * 16;
        int localZ = Math.floorMod(chunkZ, 16) * 16;
        tile.put(localX, localZ, sample(argb, 32, "minecraft:plains", "minecraft:stone"));
    }

    private static boolean chunkPixelExplored(MapTileSnapshot tile, int chunkX, int chunkZ) {
        int localX = Math.floorMod(chunkX, 16) * 16;
        int localZ = Math.floorMod(chunkZ, 16) * 16;
        return tile.exploredAt(localX, localZ);
    }

    private static boolean storedChunkExplored(
            TileStore store,
            MapTileKey key,
            int chunkX,
            int chunkZ
    ) throws Exception {
        return store.load(key)
                .map(TileStore.LoadResult::tile)
                .map(tile -> chunkPixelExplored(tile, chunkX, chunkZ))
                .orElse(false);
    }

    private static byte[] withSchemaVersion(byte[] bytes, int schemaVersion) {
        if (bytes.length < 8) {
            throw new IllegalArgumentException("Encoded persistence fixture is too short");
        }
        byte[] updated = Arrays.copyOf(bytes, bytes.length);
        updated[4] = (byte) (schemaVersion >>> 24);
        updated[5] = (byte) (schemaVersion >>> 16);
        updated[6] = (byte) (schemaVersion >>> 8);
        updated[7] = (byte) schemaVersion;
        return updated;
    }

    private static Path sparseFile(Path path, long bytes, long timestamp) throws Exception {
        Files.createDirectories(path.getParent());
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            file.setLength(bytes);
        }
        Files.setLastModifiedTime(path, FileTime.fromMillis(timestamp));
        return path;
    }

    private static MapSample sample(int argb, int height, String biome, String block) {
        return new MapSample(argb, (short) height, biome, block, (byte) 0, MapSample.FLAG_EXPLORED);
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed scenario: " + scenario);
        }
    }

    private static void deleteTree(Path directory) throws Exception {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted((left, right) -> right.getNameCount() - left.getNameCount()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
