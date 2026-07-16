package com.zoyluo.minecraftmap.capture;

import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import net.minecraft.block.BlockState;
import net.minecraft.block.MapColor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.source.BiomeCoords;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

public final class ClientChunkSnapshotter {
    private static final String UNKNOWN_ID = "minecraft:unknown";
    private static final int FALLBACK_RGB = 0x7F7F7F;
    private static final int MAX_STORED_WATER_DEPTH = 255;

    private final MinecraftClient client;
    private final BlockColors blockColors;

    public ClientChunkSnapshotter(MinecraftClient client) {
        this.client = Objects.requireNonNull(client, "client");
        this.blockColors = client.getBlockColors();
    }

    public Optional<ChunkMapSnapshot> captureIfLoaded(
            long sessionId,
            String profileId,
            String dimensionId,
            MapLayer layer,
            int chunkX,
            int chunkZ
    ) {
        requireClientThread();
        ClientWorld world = client.world;
        if (world == null) {
            return Optional.empty();
        }
        WorldChunk chunk = world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
        if (chunk == null) {
            return Optional.empty();
        }
        return Optional.of(captureLoaded(sessionId, profileId, dimensionId, layer, world, chunk));
    }

    public ChunkMapSnapshot captureLoaded(
            long sessionId,
            String profileId,
            String dimensionId,
            MapLayer layer,
            ClientWorld world,
            WorldChunk chunk
    ) {
        requireClientThread();
        requireStableText(profileId, "profileId");
        requireStableText(dimensionId, "dimensionId");
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(chunk, "chunk");
        if (world != client.world || chunk.getWorld() != world) {
            throw new IllegalArgumentException("Chunk snapshot must use the active client world");
        }
        String activeDimension = world.getRegistryKey().getValue().toString();
        if (!dimensionId.equals(activeDimension)) {
            throw new IllegalArgumentException("Dimension identifier does not match the active client world");
        }

        int[] baseRgb = new int[ChunkMapSnapshot.PIXELS];
        int[] tintRgb = new int[ChunkMapSnapshot.PIXELS];
        short[] height = new short[ChunkMapSnapshot.PIXELS];
        byte[] waterDepth = new byte[ChunkMapSnapshot.PIXELS];
        byte[] flags = new byte[ChunkMapSnapshot.PIXELS];
        String[] biomeId = new String[ChunkMapSnapshot.PIXELS];
        String[] blockId = new String[ChunkMapSnapshot.PIXELS];
        Arrays.fill(tintRgb, -1);
        Arrays.fill(height, Short.MIN_VALUE);
        Arrays.fill(biomeId, UNKNOWN_ID);
        Arrays.fill(blockId, UNKNOWN_ID);

        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;
        int originX = CaptureCoordinates.chunkOrigin(chunkX);
        int originZ = CaptureCoordinates.chunkOrigin(chunkZ);
        BlockPos.Mutable position = new BlockPos.Mutable();
        WorldColumnAccess columnAccess = new WorldColumnAccess(world, chunk, position);

        for (int localZ = 0; localZ < ChunkMapSnapshot.WIDTH; localZ++) {
            for (int localX = 0; localX < ChunkMapSnapshot.WIDTH; localX++) {
                Selection selection = selectColumn(
                        world,
                        chunk,
                        layer,
                        originX + localX,
                        originZ + localZ,
                        localX,
                        localZ,
                        position,
                        columnAccess
                );
                if (selection == null) {
                    continue;
                }
                int index = localZ * ChunkMapSnapshot.WIDTH + localX;
                captureSample(
                        world,
                        chunk,
                        position,
                        originX + localX,
                        selection.y(),
                        originZ + localZ,
                        selection.roofed(),
                        layer.kind() == MapLayer.Kind.SURFACE,
                        index,
                        baseRgb,
                        tintRgb,
                        height,
                        waterDepth,
                        flags,
                        biomeId,
                        blockId
                );
            }
        }

        return new ChunkMapSnapshot(
                sessionId,
                profileId,
                dimensionId,
                layer,
                chunkX,
                chunkZ,
                baseRgb,
                tintRgb,
                height,
                waterDepth,
                flags,
                biomeId,
                blockId
        );
    }

    private Selection selectColumn(
            ClientWorld world,
            WorldChunk chunk,
            MapLayer layer,
            int blockX,
            int blockZ,
            int localX,
            int localZ,
            BlockPos.Mutable position,
            WorldColumnAccess columnAccess
    ) {
        if (layer.kind() == MapLayer.Kind.SURFACE) {
            int surfaceY = chunk.sampleHeightmap(Heightmap.Type.WORLD_SURFACE, localX, localZ);
            if (world.isOutOfHeightLimit(surfaceY)) {
                return null;
            }
            position.set(blockX, surfaceY, blockZ);
            return chunk.getBlockState(position).isAir() ? null : new Selection(surfaceY, false);
        }

        int bandMinimumY = layer.minimumY();
        int bandMaximumY = layer.maximumY();
        columnAccess.moveTo(blockX, blockZ);
        CaveColumnSelector.Result selected = CaveColumnSelector.select(
                bandMinimumY,
                bandMaximumY,
                world.getBottomY(),
                world.getTopYInclusive(),
                columnAccess
        );
        if (selected == null) {
            return null;
        }
        boolean roofed = selected.blockingAboveWithinBand()
                || hasOverheadCollision(columnAccess, bandMaximumY, world.getTopYInclusive());
        return new Selection(selected.floorY(), roofed);
    }

    private static boolean hasOverheadCollision(
            WorldColumnAccess column,
            int bandMaximumY,
            int worldTopY
    ) {
        int maximumY = Math.min(worldTopY, bandMaximumY + CaptureCoordinates.HEIGHT_BAND);
        for (int y = bandMaximumY + 1; y <= maximumY; y++) {
            if (column.isBlocking(y)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUsableSurface(ClientWorld world, BlockPos position, BlockState state) {
        return !state.getFluidState().isEmpty() || !state.getCollisionShape(world, position).isEmpty();
    }

    private void captureSample(
            ClientWorld world,
            WorldChunk chunk,
            BlockPos.Mutable position,
            int blockX,
            int blockY,
            int blockZ,
            boolean roofed,
            boolean surfaceLayer,
            int index,
            int[] baseRgb,
            int[] tintRgb,
            short[] height,
            byte[] waterDepth,
            byte[] flags,
            String[] biomeId,
            String[] blockId
    ) {
        position.set(blockX, blockY, blockZ);
        BlockState state = chunk.getBlockState(position);
        FluidState fluid = state.getFluidState();
        MapColor mapColor = state.getMapColor(world, position);
        baseRgb[index] = mapColor == MapColor.CLEAR || mapColor.color == 0
                ? FALLBACK_RGB
                : mapColor.color & 0x00FFFFFF;

        int tint = blockColors.getColor(state, world, position, 0);
        tintRgb[index] = tint == -1 ? -1 : tint & 0x00FFFFFF;
        height[index] = toStoredHeight(blockY);
        waterDepth[index] = (byte) measureWaterDepth(
                world, chunk, position, blockX, blockY, blockZ, surfaceLayer
        );

        byte sampleFlags = MapSample.FLAG_EXPLORED;
        if (!fluid.isEmpty()) {
            sampleFlags |= MapSample.FLAG_LIQUID;
        }
        if (roofed) {
            sampleFlags |= ChunkMapSnapshot.FLAG_ROOF;
        }
        flags[index] = sampleFlags;
        biomeId[index] = stableBiomeId(chunk, blockX, blockY, blockZ);
        blockId[index] = stableBlockId(state);
    }

    private static int measureWaterDepth(
            ClientWorld world,
            WorldChunk chunk,
            BlockPos.Mutable position,
            int blockX,
            int surfaceY,
            int blockZ,
            boolean surfaceLayer
    ) {
        position.set(blockX, surfaceY, blockZ);
        if (!chunk.getFluidState(position).isIn(FluidTags.WATER)) {
            return 0;
        }
        if (surfaceLayer) {
            int floorY = chunk.sampleHeightmap(
                    Heightmap.Type.OCEAN_FLOOR,
                    CaptureCoordinates.localBlock(blockX),
                    CaptureCoordinates.localBlock(blockZ)
            );
            return Math.max(1, Math.min(MAX_STORED_WATER_DEPTH, surfaceY - floorY));
        }
        int depth = 0;
        for (int y = surfaceY; y >= world.getBottomY() && depth < MAX_STORED_WATER_DEPTH; y--) {
            position.set(blockX, y, blockZ);
            if (!chunk.getFluidState(position).isIn(FluidTags.WATER)) {
                break;
            }
            depth++;
        }
        position.set(blockX, surfaceY, blockZ);
        return depth;
    }

    private static String stableBiomeId(WorldChunk chunk, int blockX, int blockY, int blockZ) {
        RegistryEntry<Biome> biome = chunk.getBiomeForNoiseGen(
                BiomeCoords.fromBlock(blockX),
                BiomeCoords.fromBlock(blockY),
                BiomeCoords.fromBlock(blockZ)
        );
        return biome.getKey().map(key -> key.getValue().toString()).orElse(UNKNOWN_ID);
    }

    private static String stableBlockId(BlockState state) {
        return state.getRegistryEntry()
                .getKey()
                .map(key -> key.getValue().toString())
                .orElse(UNKNOWN_ID);
    }

    private static short toStoredHeight(int blockY) {
        if (blockY < Short.MIN_VALUE || blockY > Short.MAX_VALUE) {
            throw new IllegalArgumentException("Block height cannot be stored: " + blockY);
        }
        return (short) blockY;
    }

    private void requireClientThread() {
        if (!client.isOnThread()) {
            throw new IllegalStateException("Chunk snapshots must be captured on the Minecraft client thread");
        }
    }

    private static void requireStableText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 256) {
            throw new IllegalArgumentException(name + " must be non-empty and at most 256 characters");
        }
    }

    /** Reused for all 256 columns in one snapshot to avoid per-column lambda/object churn. */
    private static final class WorldColumnAccess implements CaveColumnSelector.ColumnAccess {
        private final ClientWorld world;
        private final WorldChunk chunk;
        private final BlockPos.Mutable position;
        private int blockX;
        private int blockZ;

        private WorldColumnAccess(ClientWorld world, WorldChunk chunk, BlockPos.Mutable position) {
            this.world = world;
            this.chunk = chunk;
            this.position = position;
        }

        private void moveTo(int blockX, int blockZ) {
            this.blockX = blockX;
            this.blockZ = blockZ;
        }

        @Override
        public boolean isUsableSurface(int blockY) {
            if (world.isOutOfHeightLimit(blockY)) {
                return false;
            }
            position.set(blockX, blockY, blockZ);
            return ClientChunkSnapshotter.isUsableSurface(
                    world,
                    position,
                    chunk.getBlockState(position)
            );
        }

        @Override
        public boolean isBlocking(int blockY) {
            if (world.isOutOfHeightLimit(blockY)) {
                return true;
            }
            position.set(blockX, blockY, blockZ);
            return !chunk.getBlockState(position).getCollisionShape(world, position).isEmpty();
        }
    }

    private record Selection(int y, boolean roofed) {
    }
}
