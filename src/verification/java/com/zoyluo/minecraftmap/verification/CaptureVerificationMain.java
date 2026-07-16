package com.zoyluo.minecraftmap.verification;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.capture.CaptureCoordinates;
import com.zoyluo.minecraftmap.capture.CaveColumnSelectorVerification;
import com.zoyluo.minecraftmap.client.render.CaveReadabilityRasterVerification;
import com.zoyluo.minecraftmap.capture.ChunkMapSnapshot;
import com.zoyluo.minecraftmap.capture.DetailedColorizer;
import com.zoyluo.minecraftmap.capture.FastColorizer;
import com.zoyluo.minecraftmap.client.render.MapRenderMathVerification;
import com.zoyluo.minecraftmap.client.render.WaypointMarkerRendererVerification;
import com.zoyluo.minecraftmap.client.screen.WorldMapScreenLayoutVerification;
import com.zoyluo.minecraftmap.lod.LodGenerator;
import com.zoyluo.minecraftmap.lod.LodLevel;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import com.zoyluo.minecraftmap.persistence.TileCodec;
import com.zoyluo.minecraftmap.persistence.TileStore;
import com.zoyluo.minecraftmap.pipeline.MapPipeline;
import com.zoyluo.minecraftmap.pipeline.MapTileRepository;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class CaptureVerificationMain {
    private static final String UNKNOWN_ID = "minecraft:unknown";

    private CaptureVerificationMain() {
    }

    public static void main(String[] args) throws Exception {
        verifyNegativeCoordinatesAndBands();
        verifySnapshotImmutability();
        verifyDetailedColorDeterminism();
        verifyFastColorPath();
        verifyLodAggregation();
        verifyPipelinePersistsBoundedCaveLayers();
        int caveProjectionChecks = CaveColumnSelectorVerification.verify();
        int caveOutlineChecks = CaveReadabilityRasterVerification.verify();
        MapRenderMathVerification.verify();
        int waypointMarkerChecks = WaypointMarkerRendererVerification.verify();
        WorldMapScreenLayoutVerification.verify();
        System.out.println("Minecraft Map capture verification: PASS (7 scenarios, "
                + caveProjectionChecks + " cave-projection checks, "
                + caveOutlineChecks + " cave-outline checks, "
                + waypointMarkerChecks + " waypoint-marker checks)");
    }

    private static void verifyNegativeCoordinatesAndBands() {
        expect(CaptureCoordinates.chunkOrigin(-1) == -16, "negative chunk origin");
        expect(CaptureCoordinates.chunkOrigin(-2) == -32, "second negative chunk origin");
        expect(CaptureCoordinates.localBlock(-1) == 15, "negative local coordinate");
        expect(CaptureCoordinates.localBlock(-16) == 0, "negative chunk boundary local coordinate");
        expect(CaptureCoordinates.bandIndex(0) == 0, "Y=0 band");
        expect(CaptureCoordinates.bandIndex(15) == 0, "Y=15 band");
        expect(CaptureCoordinates.bandIndex(16) == 1, "Y=16 band");
        expect(CaptureCoordinates.bandIndex(-1) == -1, "Y=-1 band");
        expect(CaptureCoordinates.bandIndex(-16) == -1, "Y=-16 band");
        expect(CaptureCoordinates.bandIndex(-17) == -2, "Y=-17 band");
        expect(CaptureCoordinates.bandMinimumY(-2) == -32, "negative band minimum");
        expect(CaptureCoordinates.bandMaximumY(-2) == -17, "negative band maximum");
    }

    private static void verifySnapshotImmutability() {
        SnapshotArrays arrays = flatArrays();
        arrays.baseRgb()[0] = 0x112233;
        ChunkMapSnapshot snapshot = snapshot(arrays);
        arrays.baseRgb()[0] = 0xFFFFFF;
        expect(snapshot.baseRgb()[0] == 0x112233, "constructor copies primitive arrays");

        int[] exposed = snapshot.baseRgb();
        exposed[0] = 0;
        expect(snapshot.baseRgb()[0] == 0x112233, "accessor returns defensive copy");

        String[] exposedIds = snapshot.blockId();
        exposedIds[0] = "minecraft:air";
        expect(snapshot.blockId()[0].equals(UNKNOWN_ID), "identifier array is protected");
    }

    private static void verifyDetailedColorDeterminism() {
        DetailedColorizer colorizer = new DetailedColorizer();
        int centerX = 8;
        int centerZ = 8;
        int center = centerZ * ChunkMapSnapshot.WIDTH + centerX;

        SnapshotArrays openArrays = flatArrays();
        openArrays.baseRgb()[center] = 0x80A0C0;
        openArrays.waterDepth()[center] = 12;
        openArrays.flags()[center] = (byte) (MapSample.FLAG_EXPLORED | MapSample.FLAG_LIQUID);
        openArrays.height()[center - 1] = 72;
        openArrays.height()[center + 1] = 68;
        openArrays.height()[center - ChunkMapSnapshot.WIDTH] = 73;
        openArrays.height()[center + ChunkMapSnapshot.WIDTH] = 67;
        ChunkMapSnapshot open = snapshot(openArrays);

        MapSample first = colorizer.colorize(open, centerX, centerZ);
        MapSample second = colorizer.colorize(open, centerX, centerZ);
        expect(first.equals(second), "Detailed color output is deterministic");
        expect(first.explored(), "Detailed color keeps explored flag");
        expect(Byte.toUnsignedInt(first.waterDepth()) == 12, "Detailed color keeps water depth");

        SnapshotArrays roofArrays = copy(openArrays);
        roofArrays.flags()[center] |= ChunkMapSnapshot.FLAG_ROOF;
        MapSample roofed = colorizer.colorize(snapshot(roofArrays), centerX, centerZ);
        expect(red(roofed.argb()) < red(first.argb()), "roof flag darkens covered samples");

        SnapshotArrays tintArrays = flatArrays();
        tintArrays.tintRgb()[center] = 0x336699;
        MapSample tinted = colorizer.colorize(snapshot(tintArrays), centerX, centerZ);
        expect(tinted.argb() == 0xFF336699, "biome tint is preferred on flat terrain");

        SnapshotArrays unexploredArrays = flatArrays();
        unexploredArrays.flags()[center] = 0;
        MapSample unexplored = colorizer.colorize(snapshot(unexploredArrays), centerX, centerZ);
        expect(unexplored.argb() == 0xFF000000, "unexplored sample remains opaque black");
    }

    private static void verifyLodAggregation() {
        LodGenerator generator = new LodGenerator();
        int[] uniformArgb = new int[8 * 8];
        byte[] uniformFlags = new byte[uniformArgb.length];
        Arrays.fill(uniformArgb, 0xFF123456);
        Arrays.fill(uniformFlags, MapSample.FLAG_EXPLORED);

        for (int scale : new int[]{2, 4, 8}) {
            LodLevel level = generator.generate(8, 8, uniformArgb, uniformFlags, scale);
            expect(level.width() == 8 / scale && level.height() == 8 / scale, scale + "x dimensions");
            expect(level.argbAt(0, 0) == 0xFF123456, scale + "x uniform color");
            expect(level.coverageAt(0, 0) == scale * scale, scale + "x coverage");
        }

        int[] sparseArgb = new int[4 * 4];
        byte[] sparseFlags = new byte[sparseArgb.length];
        sparseArgb[0] = 0xFFFF0000;
        sparseArgb[1] = 0xFF00FF00;
        sparseArgb[4] = 0xFF0000FF;
        sparseArgb[5] = 0xFFFFFFFF;
        sparseFlags[0] = MapSample.FLAG_EXPLORED;
        sparseFlags[1] = MapSample.FLAG_EXPLORED;
        sparseFlags[4] = MapSample.FLAG_EXPLORED;
        sparseFlags[5] = MapSample.FLAG_EXPLORED;
        sparseArgb[8] = 0xFF204060;
        sparseFlags[8] = MapSample.FLAG_EXPLORED;

        LodLevel sparse = generator.generate(4, 4, sparseArgb, sparseFlags, 2);
        expect(sparse.argbAt(0, 0) == 0xFF808080, "LOD averages explored pixels with deterministic rounding");
        expect(sparse.coverageAt(0, 0) == 4, "LOD records explored coverage");
        expect(sparse.argbAt(1, 0) == 0xFF000000 && !sparse.exploredAt(1, 0), "empty LOD cell remains black");
        expect(sparse.argbAt(0, 1) == 0xFF204060 && sparse.coverageAt(0, 1) == 1, "sparse LOD ignores unexplored pixels");

        LodLevel repeated = generator.generate(4, 4, sparseArgb, sparseFlags, 2);
        expect(Arrays.equals(sparse.argb(), repeated.argb()), "LOD color generation is deterministic");
        expect(Arrays.equals(sparse.coverage(), repeated.coverage()), "LOD coverage generation is deterministic");

        int[] exposed = sparse.argb();
        exposed[0] = 0;
        expect(sparse.argbAt(0, 0) == 0xFF808080, "LOD result is immutable");

        int tilePixels = 256 * 256;
        int[] tileArgb = new int[tilePixels];
        byte[] tileFlags = new byte[tilePixels];
        Arrays.fill(tileArgb, 0xFFABCDEF);
        Arrays.fill(tileFlags, MapSample.FLAG_EXPLORED);
        MapTileSnapshot tile = new MapTileSnapshot(
                new MapTileKey("profile", "minecraft:overworld", MapLayer.surface(), 0, 0),
                1L,
                tileArgb,
                new short[tilePixels],
                new short[tilePixels],
                new short[tilePixels],
                new byte[tilePixels],
                tileFlags,
                List.of(UNKNOWN_ID),
                List.of(UNKNOWN_ID)
        );
        List<LodLevel> standard = generator.generateStandardLevels(tile);
        expect(standard.stream().map(LodLevel::scale).toList().equals(List.of(2, 4, 8)), "standard LOD levels");
        expect(standard.getLast().width() == 32 && standard.getLast().argbAt(0, 0) == 0xFFABCDEF,
                "8x tile LOD output");
    }

    private static void verifyFastColorPath() {
        FastColorizer colorizer = new FastColorizer();
        SnapshotArrays arrays = flatArrays();
        int centerX = 8;
        int centerZ = 8;
        int center = centerZ * ChunkMapSnapshot.WIDTH + centerX;
        arrays.baseRgb()[center] = 0x224466;
        arrays.tintRgb()[center] = 0x336699;
        arrays.waterDepth()[center] = 17;
        arrays.flags()[center] = (byte) (MapSample.FLAG_EXPLORED
                | MapSample.FLAG_LIQUID
                | ChunkMapSnapshot.FLAG_ROOF);
        arrays.height()[center - 1] = 100;
        arrays.height()[center + 1] = 20;

        MapSample fast = colorizer.colorize(snapshot(arrays), centerX, centerZ);
        expect(fast.argb() == 0xFF336699, "Fast color prefers tint without detailed shading");
        expect(Byte.toUnsignedInt(fast.waterDepth()) == 17, "Fast color retains query metadata");
        expect((fast.flags() & ChunkMapSnapshot.FLAG_ROOF) != 0, "Fast color retains flags");

        arrays.flags()[center] = 0;
        MapSample unexplored = colorizer.colorize(snapshot(arrays), centerX, centerZ);
        expect(unexplored.argb() == 0xFF000000, "Fast color keeps unexplored pixels black");
    }

    private static void verifyPipelinePersistsBoundedCaveLayers() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-cave-pipeline-");
        List<Exception> ioFailures = new ArrayList<>();
        List<RuntimeException> pipelineFailures = new ArrayList<>();
        MapTileRepository repository = new MapTileRepository(
                new TileStore(directory, new TileCodec()),
                32L * 1024L * 1024L,
                64L * 1024L * 1024L,
                ioFailures::add
        );
        MapPipeline pipeline = new MapPipeline(1L, repository, true, pipelineFailures::add);
        try {
            int chunkX = 2;
            int chunkZ = 3;
            for (int layer = 0; layer <= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                long expectedProcessed = pipeline.processedJobs() + 1L;
                expect(pipeline.submit(snapshot(flatArrays(), new MapLayer(MapLayer.Kind.CAVE, layer), chunkX, chunkZ)),
                        "pipeline accepts cave layer " + layer);
                awaitProcessed(pipeline, expectedProcessed);
            }
            int dualChunkX = 4;
            int dualChunkZ = 5;
            MapLayer dualCave = MapLayer.caveAt(40);
            long bothLayersProcessed = pipeline.processedJobs() + 2L;
            expect(pipeline.submit(snapshot(flatArrays(), MapLayer.surface(), dualChunkX, dualChunkZ)),
                    "pipeline accepts surface work beside cave work for one chunk");
            expect(pipeline.submit(snapshot(flatArrays(), dualCave, dualChunkX, dualChunkZ)),
                    "pipeline accepts cave work beside surface work for one chunk");
            awaitProcessed(pipeline, bothLayersProcessed);
            expect(repository.active(new MapTileKey(
                            "profile", "minecraft:overworld", MapLayer.surface(), 0, 0
                    ))
                    .map(tile -> tile.exploredAt(dualChunkX * 16, dualChunkZ * 16))
                    .orElse(false), "surface work remains current when cave work follows");
            expect(repository.active(new MapTileKey(
                            "profile", "minecraft:overworld", dualCave, 0, 0
                    ))
                    .map(tile -> tile.exploredAt(dualChunkX * 16, dualChunkZ * 16))
                    .orElse(false), "cave work remains current when surface work precedes it");
            expect(ioFailures.isEmpty(), "pipeline cave writes have no I/O failures");
            expect(pipelineFailures.isEmpty(), "pipeline cave writes have no compute failures");
            expect(repository.active(new MapTileKey(
                            "profile", "minecraft:overworld", new MapLayer(MapLayer.Kind.CAVE, 0), 0, 0
                    ))
                    .map(tile -> !tile.exploredAt(chunkX * 16, chunkZ * 16))
                    .orElse(false), "pipeline routes cave writes through active-cache eviction");
            for (int layer = 1; layer <= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK; layer++) {
                int retainedLayer = layer;
                expect(repository.active(new MapTileKey(
                                "profile",
                                "minecraft:overworld",
                                new MapLayer(MapLayer.Kind.CAVE, retainedLayer),
                                0,
                                0
                        ))
                        .map(tile -> tile.exploredAt(chunkX * 16, chunkZ * 16))
                        .orElse(false), "pipeline retains cave layer " + retainedLayer);
            }
        } finally {
            pipeline.close();
            repository.whenDrained().get(5L, TimeUnit.SECONDS);
            deleteTree(directory);
        }
    }

    private static void awaitProcessed(MapPipeline pipeline, long expected) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (pipeline.processedJobs() < expected && System.nanoTime() < deadline) {
            Thread.sleep(5L);
        }
        expect(pipeline.processedJobs() >= expected, "pipeline cave write completes before timeout");
    }

    private static SnapshotArrays flatArrays() {
        int[] baseRgb = new int[ChunkMapSnapshot.PIXELS];
        int[] tintRgb = new int[ChunkMapSnapshot.PIXELS];
        short[] height = new short[ChunkMapSnapshot.PIXELS];
        byte[] waterDepth = new byte[ChunkMapSnapshot.PIXELS];
        byte[] flags = new byte[ChunkMapSnapshot.PIXELS];
        String[] biomeId = new String[ChunkMapSnapshot.PIXELS];
        String[] blockId = new String[ChunkMapSnapshot.PIXELS];
        Arrays.fill(baseRgb, 0x808080);
        Arrays.fill(tintRgb, -1);
        Arrays.fill(height, (short) 70);
        Arrays.fill(flags, MapSample.FLAG_EXPLORED);
        Arrays.fill(biomeId, UNKNOWN_ID);
        Arrays.fill(blockId, UNKNOWN_ID);
        return new SnapshotArrays(baseRgb, tintRgb, height, waterDepth, flags, biomeId, blockId);
    }

    private static SnapshotArrays copy(SnapshotArrays source) {
        return new SnapshotArrays(
                source.baseRgb().clone(),
                source.tintRgb().clone(),
                source.height().clone(),
                source.waterDepth().clone(),
                source.flags().clone(),
                source.biomeId().clone(),
                source.blockId().clone()
        );
    }

    private static ChunkMapSnapshot snapshot(SnapshotArrays arrays) {
        return snapshot(arrays, MapLayer.surface(), -1, -1);
    }

    private static ChunkMapSnapshot snapshot(
            SnapshotArrays arrays,
            MapLayer layer,
            int chunkX,
            int chunkZ
    ) {
        return new ChunkMapSnapshot(
                1L,
                "profile",
                "minecraft:overworld",
                layer,
                chunkX,
                chunkZ,
                arrays.baseRgb(),
                arrays.tintRgb(),
                arrays.height(),
                arrays.waterDepth(),
                arrays.flags(),
                arrays.biomeId(),
                arrays.blockId()
        );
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

    private static int red(int argb) {
        return argb >>> 16 & 0xFF;
    }

    private static void expect(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed scenario: " + scenario);
        }
    }

    private record SnapshotArrays(
            int[] baseRgb,
            int[] tintRgb,
            short[] height,
            byte[] waterDepth,
            byte[] flags,
            String[] biomeId,
            String[] blockId
    ) {
    }
}
