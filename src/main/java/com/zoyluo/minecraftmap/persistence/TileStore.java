package com.zoyluo.minecraftmap.persistence;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapSample;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class TileStore {
    public record LoadResult(MapTileSnapshot tile, boolean recoveredFromBackup) {
    }

    public record CaveSaveResult(
            MapTileSnapshot savedTile,
            Optional<MapTileKey> evictedKey,
            Optional<MapTileSnapshot> evictedTile,
            CaveLayerRetention retention,
            boolean recoveredRetentionFromBackup
    ) {
        public CaveSaveResult {
            Objects.requireNonNull(savedTile, "savedTile");
            Objects.requireNonNull(evictedKey, "evictedKey");
            Objects.requireNonNull(evictedTile, "evictedTile");
            Objects.requireNonNull(retention, "retention");
        }
    }

    private record DiscoveredLayer(int layerIndex, long modifiedMillis, long[] exploredChunkWords) {
        private DiscoveredLayer {
            exploredChunkWords = exploredChunkWords.clone();
        }

        private boolean chunkIsExplored(int slot) {
            return (exploredChunkWords[slot >>> 6] & (1L << (slot & 63))) != 0L;
        }
    }

    private static final int MAXIMUM_DISCOVERED_CAVE_FILES = 512;
    private static final int MAXIMUM_DISCOVERY_ENTRIES = 1_024;
    private static final Comparator<DiscoveredLayer> DISCOVERY_ORDER = Comparator
            .comparingLong(DiscoveredLayer::modifiedMillis)
            .thenComparingInt(DiscoveredLayer::layerIndex);
    private static final ConcurrentHashMap<Path, RootState> ROOT_STATES = new ConcurrentHashMap<>();

    private final Path root;
    private final TileCodec codec;
    private final CaveLayerRetentionStore retentionStore;
    private final Object accessLock;

    public TileStore(Path root, TileCodec codec) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        this.codec = Objects.requireNonNull(codec, "codec");
        RootState state = ROOT_STATES.computeIfAbsent(
                this.root,
                ignored -> new RootState(new Object(), new AtomicLong())
        );
        this.retentionStore = new CaveLayerRetentionStore(this.root, state.retentionVersion());
        this.accessLock = state.accessLock();
    }

    /** A root-wide lock and version prevent reconnecting repositories from racing stale LRUs. */
    private record RootState(Object accessLock, AtomicLong retentionVersion) {
        private RootState {
            Objects.requireNonNull(accessLock, "accessLock");
            Objects.requireNonNull(retentionVersion, "retentionVersion");
        }
    }

    public void save(MapTileSnapshot tile) throws IOException {
        synchronized (accessLock) {
            saveRaw(tile);
        }
    }

    /**
     * Atomically advances a chunk's persistent cave-layer LRU before saving its new pixels.
     * The metadata is the visibility authority, so a crash between metadata and tile writes
     * can hide data but can never expose a ninth retained layer.
     */
    public CaveSaveResult saveCaveChunk(MapTileSnapshot tile, int chunkX, int chunkZ) throws IOException {
        Objects.requireNonNull(tile, "tile");
        if (tile.key().layer().kind() != MapLayer.Kind.CAVE) {
            throw new IllegalArgumentException("saveCaveChunk requires a cave tile");
        }
        CaveLayerRetention.Key retentionKey = CaveLayerRetention.Key.from(tile.key());
        int expectedTileX = Math.floorDiv(chunkX, CaveLayerRetention.CHUNKS_PER_TILE_AXIS);
        int expectedTileZ = Math.floorDiv(chunkZ, CaveLayerRetention.CHUNKS_PER_TILE_AXIS);
        if (expectedTileX != retentionKey.tileX() || expectedTileZ != retentionKey.tileZ()) {
            throw new IllegalArgumentException("Chunk does not belong to the cave tile");
        }

        synchronized (accessLock) {
            CaveLayerRetentionStore.LoadResult loaded = retentionStore.loadOrDiscover(
                    tile.key(),
                    this::discoverCaveRetention
            );
            CaveLayerRetention.TouchResult touched = loaded.retention().touch(
                    chunkX,
                    chunkZ,
                    tile.key().layer().index()
            );
            CaveLayerRetention retention = touched.retention();

            OptionalInt evictedLayer = touched.evictedLayer();
            Optional<MapTileKey> evictedKey = Optional.empty();
            if (evictedLayer.isPresent()) {
                evictedKey = Optional.of(new MapTileKey(
                        tile.key().profileId(),
                        tile.key().dimensionId(),
                        new MapLayer(MapLayer.Kind.CAVE, evictedLayer.getAsInt()),
                        tile.key().tileX(),
                        tile.key().tileZ()
                ));
            }

            // Retention is the transaction authority. Reject any newer tile copy before it is
            // advanced, including a newer backup hidden behind an otherwise valid primary.
            validateExistingTileCopies(tile.key());
            if (evictedKey.isPresent()) {
                validateExistingTileCopies(evictedKey.orElseThrow());
            }

            // Persist the bounded authority before clearing the victim or exposing the new layer.
            retentionStore.save(retention);

            Optional<MapTileSnapshot> evictedTile = Optional.empty();
            if (evictedKey.isPresent()) {
                MapTileKey victimKey = evictedKey.orElseThrow();
                Optional<LoadResult> victim = loadRaw(victimKey, false);
                if (victim.isPresent()) {
                    MapTileSnapshot boundedVictim = retention.mask(victim.orElseThrow().tile());
                    if (boundedVictim != victim.orElseThrow().tile()) {
                        saveRaw(boundedVictim);
                    }
                    evictedTile = Optional.of(boundedVictim);
                }
            }

            MapTileSnapshot boundedIncoming = retention.mask(tile);
            saveRaw(boundedIncoming);
            return new CaveSaveResult(
                    boundedIncoming,
                    evictedKey,
                    evictedTile,
                    retention,
                    loaded.recoveredFromBackup()
            );
        }
    }

    public Optional<LoadResult> load(MapTileKey key) throws IOException {
        synchronized (accessLock) {
            if (key.layer().kind() != MapLayer.Kind.CAVE) {
                return loadRaw(key, true);
            }
            CaveLayerRetentionStore.LoadResult retention = retentionStore.loadOrDiscover(
                    key,
                    this::discoverCaveRetention
            );
            if (!retention.retention().retainsLayerAnywhere(key.layer().index())) {
                return Optional.empty();
            }
            Optional<LoadResult> raw = loadRaw(key, false);
            if (raw.isEmpty()) {
                return Optional.empty();
            }
            LoadResult loaded = raw.orElseThrow();
            DiskTileBudget.touch(pathFor(key));
            return Optional.of(new LoadResult(
                    retention.retention().mask(loaded.tile()),
                    loaded.recoveredFromBackup() || retention.recoveredFromBackup()
            ));
        }
    }

    private void restorePrimaryBestEffort(Path path, Path backup) {
        try {
            byte[] backupBytes = BoundedFileReader.read(backup, TileCodec.MAX_ENCODED_FILE_BYTES);
            AtomicFileWriter.write(path, backupBytes, TileCodec.MAX_ENCODED_FILE_BYTES, codec::decode);
        } catch (IOException ignored) {
            // The validated backup remains the read source; do not sacrifice availability.
        }
    }

    public DiskTileBudget.Result enforceBudget(long maximumBytes) throws IOException {
        synchronized (accessLock) {
            return DiskTileBudget.enforce(root, maximumBytes);
        }
    }

    public Path pathFor(MapTileKey key) {
        String profile = StablePathNames.requireSafeSegment(key.profileId(), "profileId");
        String dimension = StablePathNames.sha256Prefix(key.dimensionId());
        Path resolved = root
                .resolve(profile)
                .resolve(dimension)
                .resolve(key.layer().storageName())
                .resolve(key.tileX() + "_" + key.tileZ() + ".mmt")
                .normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Tile path escapes its data root");
        }
        return resolved;
    }

    private void saveRaw(MapTileSnapshot tile) throws IOException {
        Path path = pathFor(tile.key());
        byte[] encoded = codec.encode(tile);
        AtomicFileWriter.write(
                path,
                encoded,
                TileCodec.MAX_ENCODED_FILE_BYTES,
                bytes -> {
                    MapTileSnapshot decoded = codec.decode(bytes);
                    if (!decoded.key().equals(tile.key()) || decoded.revision() != tile.revision()) {
                        throw new IOException("Tile verification mismatch for " + tile.key());
                    }
                },
                codec::decode
        );
    }

    private void validateExistingTileCopies(MapTileKey key) throws IOException {
        validateExistingTileCopy(pathFor(key));
        validateExistingTileCopy(AtomicFileWriter.backupPath(pathFor(key)));
    }

    private void validateExistingTileCopy(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            codec.decode(BoundedFileReader.read(path, TileCodec.MAX_ENCODED_FILE_BYTES));
        } catch (UnsupportedDataVersionException unsupportedVersion) {
            throw unsupportedVersion;
        } catch (IOException invalidCurrentSchema) {
            // This preflight only establishes downgrade safety. Existing corruption is handled by
            // loadRaw/saveRaw after the retention authority has passed all future-schema checks.
        }
    }

    private Optional<LoadResult> loadRaw(MapTileKey key, boolean touch) throws IOException {
        Path path = pathFor(key);
        Path backup = AtomicFileWriter.backupPath(path);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            MapTileSnapshot recovered = readExpected(backup, key);
            restorePrimaryBestEffort(path, backup);
            return Optional.of(new LoadResult(recovered, true));
        }
        try {
            MapTileSnapshot loaded = readExpected(path, key);
            if (touch) {
                DiskTileBudget.touch(path);
            }
            return Optional.of(new LoadResult(loaded, false));
        } catch (UnsupportedDataVersionException unsupportedVersion) {
            throw unsupportedVersion;
        } catch (IOException primaryFailure) {
            if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
                throw primaryFailure;
            }
            try {
                MapTileSnapshot recovered = readExpected(backup, key);
                quarantine(path);
                restorePrimaryBestEffort(path, backup);
                if (touch) {
                    DiskTileBudget.touch(path);
                }
                return Optional.of(new LoadResult(recovered, true));
            } catch (UnsupportedDataVersionException unsupportedVersion) {
                throw unsupportedVersion;
            } catch (IOException backupFailure) {
                primaryFailure.addSuppressed(backupFailure);
                throw primaryFailure;
            }
        }
    }

    private CaveLayerRetention discoverCaveRetention(CaveLayerRetention.Key key) throws IOException {
        Path dimensionDirectory = root
                .resolve(StablePathNames.requireSafeSegment(key.profileId(), "profileId"))
                .resolve(StablePathNames.sha256Prefix(key.dimensionId()))
                .normalize();
        if (!dimensionDirectory.startsWith(root)
                || !Files.isDirectory(dimensionDirectory, LinkOption.NOFOLLOW_LINKS)) {
            return CaveLayerRetention.empty(key);
        }

        PriorityQueue<DiscoveredLayer> discovered = new PriorityQueue<>(
                MAXIMUM_DISCOVERED_CAVE_FILES,
                DISCOVERY_ORDER
        );
        int scannedEntries = 0;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dimensionDirectory)) {
            for (Path directory : children) {
                scannedEntries++;
                if (scannedEntries > MAXIMUM_DISCOVERY_ENTRIES) {
                    throw new IOException("Legacy cave discovery exceeded the safety limit of "
                            + MAXIMUM_DISCOVERY_ENTRIES + " directory entries");
                }
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String directoryName = directory.getFileName().toString();
                if (!directoryName.startsWith("cave_")) {
                    continue;
                }
                OptionalInt layer = parseCaveLayer(directoryName);
                if (layer.isEmpty()) {
                    continue;
                }
                MapTileKey tileKey = new MapTileKey(
                        key.profileId(),
                        key.dimensionId(),
                        new MapLayer(MapLayer.Kind.CAVE, layer.getAsInt()),
                        key.tileX(),
                        key.tileZ()
                );
                Path primary = pathFor(tileKey);
                Path backup = AtomicFileWriter.backupPath(primary);
                Path source = null;
                MapTileSnapshot tile = null;
                if (Files.isRegularFile(primary, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        tile = readExpected(primary, tileKey);
                        source = primary;
                    } catch (UnsupportedDataVersionException unsupportedVersion) {
                        throw unsupportedVersion;
                    } catch (IOException corruptPrimary) {
                        // Discovery remains read-only; the normal load path handles quarantine/restore.
                    }
                }
                if (tile == null && Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        tile = readExpected(backup, tileKey);
                        source = backup;
                    } catch (UnsupportedDataVersionException unsupportedVersion) {
                        throw unsupportedVersion;
                    } catch (IOException corruptBackup) {
                        // Both copies remain available for the normal diagnostic/rebuild flow.
                    }
                }
                if (tile != null && source != null) {
                    // Never retain the full decoded snapshot: a 32-byte chunk footprint is enough
                    // to reconstruct each chunk's eight-entry LRU after chronological ordering.
                    DiscoveredLayer candidate = new DiscoveredLayer(
                            layer.getAsInt(),
                            Files.getLastModifiedTime(source, LinkOption.NOFOLLOW_LINKS).toMillis(),
                            exploredChunkWords(tile)
                    );
                    if (discovered.size() < MAXIMUM_DISCOVERED_CAVE_FILES) {
                        discovered.offer(candidate);
                    } else if (DISCOVERY_ORDER.compare(candidate, discovered.element()) > 0) {
                        discovered.remove();
                        discovered.offer(candidate);
                    }
                }
            }
        } catch (DirectoryIteratorException iterationFailure) {
            throw iterationFailure.getCause();
        }
        List<DiscoveredLayer> chronological = new ArrayList<>(discovered);
        chronological.sort(DISCOVERY_ORDER);

        List<List<Integer>> layersByChunk = new ArrayList<>(CaveLayerRetention.CHUNKS_PER_TILE);
        for (int slot = 0; slot < CaveLayerRetention.CHUNKS_PER_TILE; slot++) {
            layersByChunk.add(new ArrayList<>());
        }
        for (DiscoveredLayer layer : chronological) {
            for (int slot = 0; slot < CaveLayerRetention.CHUNKS_PER_TILE; slot++) {
                if (!layer.chunkIsExplored(slot)) {
                    continue;
                }
                List<Integer> retained = layersByChunk.get(slot);
                retained.remove(Integer.valueOf(layer.layerIndex()));
                retained.add(layer.layerIndex());
                if (retained.size() > MapConstants.MAX_CAVE_LAYERS_PER_CHUNK) {
                    retained.removeFirst();
                }
            }
        }
        return CaveLayerRetention.fromOrdered(key, layersByChunk);
    }

    private static long[] exploredChunkWords(MapTileSnapshot tile) {
        byte[] flags = tile.flags();
        long[] explored = new long[(CaveLayerRetention.CHUNKS_PER_TILE + Long.SIZE - 1) / Long.SIZE];
        for (int localChunkZ = 0; localChunkZ < CaveLayerRetention.CHUNKS_PER_TILE_AXIS; localChunkZ++) {
            for (int localChunkX = 0; localChunkX < CaveLayerRetention.CHUNKS_PER_TILE_AXIS; localChunkX++) {
                if (!chunkIsExplored(flags, localChunkX, localChunkZ)) {
                    continue;
                }
                int slot = localChunkZ * CaveLayerRetention.CHUNKS_PER_TILE_AXIS + localChunkX;
                explored[slot >>> 6] |= 1L << (slot & 63);
            }
        }
        return explored;
    }

    private static boolean chunkIsExplored(byte[] flags, int localChunkX, int localChunkZ) {
        int startX = localChunkX * 16;
        int startZ = localChunkZ * 16;
        for (int localZ = startZ; localZ < startZ + 16; localZ++) {
            int row = localZ * MapConstants.TILE_SIZE;
            for (int localX = startX; localX < startX + 16; localX++) {
                if ((flags[row + localX] & MapSample.FLAG_EXPLORED) != 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static OptionalInt parseCaveLayer(String directoryName) {
        try {
            return OptionalInt.of(Integer.parseInt(directoryName.substring("cave_".length())));
        } catch (NumberFormatException invalid) {
            return OptionalInt.empty();
        }
    }

    private MapTileSnapshot readExpected(Path path, MapTileKey expected) throws IOException {
        MapTileSnapshot tile = codec.decode(BoundedFileReader.read(path, TileCodec.MAX_ENCODED_FILE_BYTES));
        if (!tile.key().equals(expected)) {
            throw new IOException("Tile key mismatch in " + path);
        }
        return tile;
    }

    private static void quarantine(Path corrupt) throws IOException {
        if (!Files.exists(corrupt, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        String timestamp = Long.toString(Instant.now().toEpochMilli());
        AtomicFileWriter.moveReplacing(
                corrupt,
                corrupt.resolveSibling(corrupt.getFileName() + ".corrupt-" + timestamp)
        );
    }
}
