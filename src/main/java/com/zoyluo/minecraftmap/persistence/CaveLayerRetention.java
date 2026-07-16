package com.zoyluo.minecraftmap.persistence;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Immutable per-map-tile index of the cave height bands retained by each 16x16 block chunk.
 * The outer tile contains 16x16 chunks; each chunk stores at most eight bands in LRU order.
 */
public final class CaveLayerRetention {
    public static final int CHUNKS_PER_TILE_AXIS = MapConstants.TILE_SIZE / 16;
    public static final int CHUNKS_PER_TILE = CHUNKS_PER_TILE_AXIS * CHUNKS_PER_TILE_AXIS;

    public record Key(String profileId, String dimensionId, int tileX, int tileZ) {
        public Key {
            requireStableText(profileId, "profileId");
            requireStableText(dimensionId, "dimensionId");
        }

        public static Key from(MapTileKey tileKey) {
            Objects.requireNonNull(tileKey, "tileKey");
            if (tileKey.layer().kind() != MapLayer.Kind.CAVE) {
                throw new IllegalArgumentException("Cave retention requires a cave tile key");
            }
            return new Key(tileKey.profileId(), tileKey.dimensionId(), tileKey.tileX(), tileKey.tileZ());
        }

        private static void requireStableText(String value, String name) {
            Objects.requireNonNull(value, name);
            if (value.isBlank() || value.length() > 256) {
                throw new IllegalArgumentException(name + " must be non-empty and at most 256 characters");
            }
        }
    }

    public record TouchResult(CaveLayerRetention retention, OptionalInt evictedLayer) {
        public TouchResult {
            Objects.requireNonNull(retention, "retention");
            Objects.requireNonNull(evictedLayer, "evictedLayer");
        }
    }

    private final Key key;
    private final List<List<Integer>> oldestFirstByChunk;

    private CaveLayerRetention(Key key, List<List<Integer>> oldestFirstByChunk) {
        this.key = Objects.requireNonNull(key, "key");
        if (oldestFirstByChunk.size() != CHUNKS_PER_TILE) {
            throw new IllegalArgumentException("Cave retention must contain " + CHUNKS_PER_TILE + " chunk entries");
        }
        List<List<Integer>> validated = new ArrayList<>(CHUNKS_PER_TILE);
        for (List<Integer> layers : oldestFirstByChunk) {
            List<Integer> copy = List.copyOf(Objects.requireNonNull(layers, "layers"));
            if (copy.size() > MapConstants.MAX_CAVE_LAYERS_PER_CHUNK) {
                throw new IllegalArgumentException("A chunk cannot retain more than "
                        + MapConstants.MAX_CAVE_LAYERS_PER_CHUNK + " cave layers");
            }
            Set<Integer> unique = new HashSet<>(copy);
            if (unique.size() != copy.size()) {
                throw new IllegalArgumentException("A chunk retention entry cannot contain duplicate layers");
            }
            validated.add(copy);
        }
        this.oldestFirstByChunk = List.copyOf(validated);
    }

    public static CaveLayerRetention empty(Key key) {
        List<List<Integer>> chunks = new ArrayList<>(CHUNKS_PER_TILE);
        for (int index = 0; index < CHUNKS_PER_TILE; index++) {
            chunks.add(List.of());
        }
        return new CaveLayerRetention(key, chunks);
    }

    static CaveLayerRetention fromOrdered(Key key, List<List<Integer>> oldestFirstByChunk) {
        return new CaveLayerRetention(key, oldestFirstByChunk);
    }

    public Key key() {
        return key;
    }

    public TouchResult touch(int chunkX, int chunkZ, int layerIndex) {
        int slot = requireChunkSlot(chunkX, chunkZ);
        List<Integer> previous = oldestFirstByChunk.get(slot);
        List<Integer> updated = new ArrayList<>(previous);
        updated.remove(Integer.valueOf(layerIndex));

        OptionalInt evicted = OptionalInt.empty();
        if (updated.size() >= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK) {
            evicted = OptionalInt.of(updated.removeFirst());
        }
        updated.add(layerIndex);

        List<List<Integer>> chunks = new ArrayList<>(oldestFirstByChunk);
        chunks.set(slot, List.copyOf(updated));
        return new TouchResult(new CaveLayerRetention(key, chunks), evicted);
    }

    public boolean retains(int chunkX, int chunkZ, int layerIndex) {
        return oldestFirstByChunk.get(requireChunkSlot(chunkX, chunkZ)).contains(layerIndex);
    }

    public List<Integer> oldestFirst(int chunkX, int chunkZ) {
        return oldestFirstByChunk.get(requireChunkSlot(chunkX, chunkZ));
    }

    public int retainedLayerCount(int chunkX, int chunkZ) {
        return oldestFirstByChunk.get(requireChunkSlot(chunkX, chunkZ)).size();
    }

    public boolean retainsLayerAnywhere(int layerIndex) {
        return oldestFirstByChunk.stream().anyMatch(layers -> layers.contains(layerIndex));
    }

    /** Returns a copy with every non-retained chunk region made unexplored and black. */
    public MapTileSnapshot mask(MapTileSnapshot tile) {
        Objects.requireNonNull(tile, "tile");
        MapTileKey tileKey = tile.key();
        if (tileKey.layer().kind() != MapLayer.Kind.CAVE || !Key.from(tileKey).equals(key)) {
            throw new IllegalArgumentException("Tile does not belong to this cave retention index");
        }

        int[] argb = tile.argb();
        short[] height = tile.height();
        short[] biomeIndex = tile.biomeIndex();
        short[] blockIndex = tile.blockIndex();
        byte[] waterDepth = tile.waterDepth();
        byte[] flags = tile.flags();
        int layerIndex = tileKey.layer().index();
        boolean changed = false;

        for (int localChunkZ = 0; localChunkZ < CHUNKS_PER_TILE_AXIS; localChunkZ++) {
            for (int localChunkX = 0; localChunkX < CHUNKS_PER_TILE_AXIS; localChunkX++) {
                int slot = localChunkZ * CHUNKS_PER_TILE_AXIS + localChunkX;
                if (oldestFirstByChunk.get(slot).contains(layerIndex)) {
                    continue;
                }
                int startX = localChunkX * 16;
                int startZ = localChunkZ * 16;
                for (int localZ = startZ; localZ < startZ + 16; localZ++) {
                    int row = localZ * MapConstants.TILE_SIZE;
                    for (int localX = startX; localX < startX + 16; localX++) {
                        int pixel = row + localX;
                        if (argb[pixel] != 0 || height[pixel] != 0 || biomeIndex[pixel] != 0
                                || blockIndex[pixel] != 0 || waterDepth[pixel] != 0 || flags[pixel] != 0) {
                            changed = true;
                            argb[pixel] = 0;
                            height[pixel] = 0;
                            biomeIndex[pixel] = 0;
                            blockIndex[pixel] = 0;
                            waterDepth[pixel] = 0;
                            flags[pixel] = 0;
                        }
                    }
                }
            }
        }
        if (!changed) {
            return tile;
        }
        if (tile.revision() == Long.MAX_VALUE) {
            throw new IllegalStateException("Tile revision is exhausted");
        }
        return new MapTileSnapshot(
                tileKey,
                tile.revision() + 1L,
                argb,
                height,
                biomeIndex,
                blockIndex,
                waterDepth,
                flags,
                tile.biomePalette(),
                tile.blockPalette()
        );
    }

    List<List<Integer>> entries() {
        return oldestFirstByChunk;
    }

    private int requireChunkSlot(int chunkX, int chunkZ) {
        int expectedTileX = Math.floorDiv(chunkX, CHUNKS_PER_TILE_AXIS);
        int expectedTileZ = Math.floorDiv(chunkZ, CHUNKS_PER_TILE_AXIS);
        if (expectedTileX != key.tileX() || expectedTileZ != key.tileZ()) {
            throw new IllegalArgumentException("Chunk does not belong to the retention tile");
        }
        int localChunkX = Math.floorMod(chunkX, CHUNKS_PER_TILE_AXIS);
        int localChunkZ = Math.floorMod(chunkZ, CHUNKS_PER_TILE_AXIS);
        return localChunkZ * CHUNKS_PER_TILE_AXIS + localChunkX;
    }
}
