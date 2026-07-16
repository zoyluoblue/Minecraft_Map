package com.zoyluo.minecraftmap.persistence;

import com.zoyluo.minecraftmap.map.MapTileKey;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded on-demand cache plus atomic persistence for per-tile cave-layer LRU metadata. */
final class CaveLayerRetentionStore {
    @FunctionalInterface
    interface Discovery {
        CaveLayerRetention discover(CaveLayerRetention.Key key) throws IOException;
    }

    record LoadResult(CaveLayerRetention retention, boolean recoveredFromBackup) {
        LoadResult {
            Objects.requireNonNull(retention, "retention");
        }
    }

    private static final int MAXIMUM_CACHED_TILES = 256;

    private record CachedRetention(CaveLayerRetention retention, long rootVersion) {
    }

    private final Path root;
    private final AtomicLong rootVersion;
    private final CaveLayerRetentionCodec codec = new CaveLayerRetentionCodec();
    private final LinkedHashMap<CaveLayerRetention.Key, CachedRetention> cache =
            new LinkedHashMap<>(16, 0.75F, true);

    CaveLayerRetentionStore(Path root, AtomicLong rootVersion) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        this.rootVersion = Objects.requireNonNull(rootVersion, "rootVersion");
    }

    LoadResult loadOrDiscover(MapTileKey tileKey, Discovery discovery) throws IOException {
        CaveLayerRetention.Key key = CaveLayerRetention.Key.from(tileKey);
        CachedRetention cached = cache.get(key);
        long currentRootVersion = rootVersion.get();
        if (cached != null && cached.rootVersion() == currentRootVersion) {
            return new LoadResult(cached.retention(), false);
        }
        cache.remove(key);

        Path path = pathFor(key);
        Path backup = AtomicFileWriter.backupPath(path);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
                CaveLayerRetention recovered = readExpected(backup, key);
                restorePrimaryBestEffort(path, backup);
                cache(recovered, rootVersion.incrementAndGet());
                return new LoadResult(recovered, true);
            }
            CaveLayerRetention discovered = Objects.requireNonNull(discovery.discover(key), "discovered");
            if (!discovered.key().equals(key)) {
                throw new IOException("Discovered cave retention identity mismatch");
            }
            // Discovery may run on the bounded reader. Cache it in memory; the sole tile writer
            // persists it with the next cave mutation rather than writing from a read lane.
            cache(discovered, currentRootVersion);
            return new LoadResult(discovered, false);
        }

        try {
            CaveLayerRetention loaded = readExpected(path, key);
            cache(loaded, currentRootVersion);
            return new LoadResult(loaded, false);
        } catch (UnsupportedDataVersionException unsupportedVersion) {
            throw unsupportedVersion;
        } catch (IOException primaryFailure) {
            if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
                throw primaryFailure;
            }
            try {
                CaveLayerRetention recovered = readExpected(backup, key);
                quarantine(path);
                restorePrimaryBestEffort(path, backup);
                cache(recovered, rootVersion.incrementAndGet());
                return new LoadResult(recovered, true);
            } catch (UnsupportedDataVersionException unsupportedVersion) {
                throw unsupportedVersion;
            } catch (IOException backupFailure) {
                primaryFailure.addSuppressed(backupFailure);
                throw primaryFailure;
            }
        }
    }

    void save(CaveLayerRetention retention) throws IOException {
        Path path = pathFor(retention.key());
        byte[] encoded = codec.encode(retention);
        AtomicFileWriter.write(
                path,
                encoded,
                CaveLayerRetentionCodec.MAX_FILE_BYTES,
                bytes -> {
                    CaveLayerRetention decoded = codec.decode(bytes);
                    if (!decoded.key().equals(retention.key())) {
                        throw new IOException("Cave retention verification identity mismatch");
                    }
                },
                codec::decode
        );
        cache(retention, rootVersion.incrementAndGet());
    }

    Path pathFor(CaveLayerRetention.Key key) {
        String profile = StablePathNames.requireSafeSegment(key.profileId(), "profileId");
        String dimension = StablePathNames.sha256Prefix(key.dimensionId());
        Path resolved = root
                .resolve(profile)
                .resolve(dimension)
                .resolve("cave-retention")
                .resolve(key.tileX() + "_" + key.tileZ() + ".mcr")
                .normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Cave retention path escapes its data root");
        }
        return resolved;
    }

    private CaveLayerRetention readExpected(Path path, CaveLayerRetention.Key expected) throws IOException {
        CaveLayerRetention retention = codec.decode(BoundedFileReader.read(
                path,
                CaveLayerRetentionCodec.MAX_FILE_BYTES
        ));
        if (!retention.key().equals(expected)) {
            throw new IOException("Cave retention identity mismatch in " + path.getFileName());
        }
        return retention;
    }

    private void cache(CaveLayerRetention retention, long version) {
        cache.put(retention.key(), new CachedRetention(retention, version));
        while (cache.size() > MAXIMUM_CACHED_TILES) {
            var oldest = cache.entrySet().iterator();
            if (oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
    }

    private void restorePrimaryBestEffort(Path path, Path backup) {
        try {
            byte[] backupBytes = BoundedFileReader.read(backup, CaveLayerRetentionCodec.MAX_FILE_BYTES);
            AtomicFileWriter.write(
                    path,
                    backupBytes,
                    CaveLayerRetentionCodec.MAX_FILE_BYTES,
                    codec::decode
            );
        } catch (IOException ignored) {
            // The validated backup remains available; recovery must not destroy it.
        }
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
