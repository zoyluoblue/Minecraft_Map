package com.zoyluo.minecraftmap.map;

import com.zoyluo.minecraftmap.MapConstants;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class MapTile {
    public static final String UNKNOWN_ID = "minecraft:unknown";

    private final MapTileKey key;
    private final int[] argb = new int[MapConstants.TILE_PIXELS];
    private final short[] height = new short[MapConstants.TILE_PIXELS];
    private final short[] biomeIndex = new short[MapConstants.TILE_PIXELS];
    private final short[] blockIndex = new short[MapConstants.TILE_PIXELS];
    private final byte[] waterDepth = new byte[MapConstants.TILE_PIXELS];
    private final byte[] flags = new byte[MapConstants.TILE_PIXELS];
    private final Palette biomes = new Palette();
    private final Palette blocks = new Palette();
    private long revision;

    public MapTile(MapTileKey key) {
        this.key = Objects.requireNonNull(key, "key");
    }

    public static MapTile fromSnapshot(MapTileSnapshot snapshot) {
        MapTile tile = new MapTile(snapshot.key());
        System.arraycopy(snapshot.argb(), 0, tile.argb, 0, MapConstants.TILE_PIXELS);
        System.arraycopy(snapshot.height(), 0, tile.height, 0, MapConstants.TILE_PIXELS);
        System.arraycopy(snapshot.biomeIndex(), 0, tile.biomeIndex, 0, MapConstants.TILE_PIXELS);
        System.arraycopy(snapshot.blockIndex(), 0, tile.blockIndex, 0, MapConstants.TILE_PIXELS);
        System.arraycopy(snapshot.waterDepth(), 0, tile.waterDepth, 0, MapConstants.TILE_PIXELS);
        System.arraycopy(snapshot.flags(), 0, tile.flags, 0, MapConstants.TILE_PIXELS);
        tile.biomes.replace(snapshot.biomePalette());
        tile.blocks.replace(snapshot.blockPalette());
        tile.revision = snapshot.revision();
        return tile;
    }

    public synchronized void put(int localX, int localZ, MapSample sample) {
        Objects.requireNonNull(sample, "sample");
        int pixel = pixelIndex(localX, localZ);
        argb[pixel] = sample.argb();
        height[pixel] = sample.height();
        biomeIndex[pixel] = biomes.index(sample.biomeId());
        blockIndex[pixel] = blocks.index(sample.blockId());
        waterDepth[pixel] = sample.waterDepth();
        flags[pixel] = sample.flags();
        revision++;
    }

    public synchronized MapTileSnapshot snapshot() {
        return new MapTileSnapshot(
                key,
                revision,
                argb,
                height,
                biomeIndex,
                blockIndex,
                waterDepth,
                flags,
                biomes.values(),
                blocks.values()
        );
    }

    public MapTileKey key() {
        return key;
    }

    public synchronized long revision() {
        return revision;
    }

    private static int pixelIndex(int localX, int localZ) {
        if (localX < 0 || localX >= MapConstants.TILE_SIZE || localZ < 0 || localZ >= MapConstants.TILE_SIZE) {
            throw new IndexOutOfBoundsException("Tile coordinates out of range: " + localX + "," + localZ);
        }
        return localZ * MapConstants.TILE_SIZE + localX;
    }

    private static final class Palette {
        private final List<String> values = new ArrayList<>();
        private final Map<String, Short> indices = new HashMap<>();

        private Palette() {
            replace(List.of(UNKNOWN_ID));
        }

        private short index(String value) {
            Short existing = indices.get(value);
            if (existing != null) {
                return existing;
            }
            if (values.size() >= 65_536) {
                return 0;
            }
            short index = (short) values.size();
            values.add(value);
            indices.put(value, index);
            return index;
        }

        private List<String> values() {
            return List.copyOf(values);
        }

        private void replace(List<String> replacements) {
            if (replacements.isEmpty() || replacements.size() > 65_536) {
                throw new IllegalArgumentException("Palette size is invalid: " + replacements.size());
            }
            values.clear();
            indices.clear();
            for (String replacement : replacements) {
                if (replacement == null || replacement.isBlank() || indices.containsKey(replacement)) {
                    throw new IllegalArgumentException("Palette contains an invalid or duplicate value");
                }
                short index = (short) values.size();
                values.add(replacement);
                indices.put(replacement, index);
            }
        }
    }
}
