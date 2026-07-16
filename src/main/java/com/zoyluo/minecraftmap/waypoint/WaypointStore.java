package com.zoyluo.minecraftmap.waypoint;

import com.zoyluo.minecraftmap.profile.RecoveringJsonFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

public final class WaypointStore {
    private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final String FILE_NAME = "waypoints.json";

    public record LoadResult(WaypointData data, boolean recoveredFromBackup, boolean repairPending) {
        public LoadResult {
            Objects.requireNonNull(data, "data");
        }

        public LoadResult(WaypointData data, boolean recoveredFromBackup) {
            this(data, recoveredFromBackup, false);
        }
    }

    private final Path file;
    private final WaypointDataCodec codec;
    private boolean initialized;
    private boolean writeBlocked;

    public WaypointStore(Path profileDirectory) {
        this(profileDirectory, new WaypointDataCodec());
    }

    WaypointStore(Path profileDirectory, WaypointDataCodec codec) {
        Path directory = Objects.requireNonNull(profileDirectory, "profileDirectory")
                .toAbsolutePath()
                .normalize();
        this.file = directory.resolve(FILE_NAME);
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    public synchronized LoadResult load() throws IOException {
        var loaded = RecoveringJsonFile.load(file, MAX_FILE_BYTES, codec::decode);
        LoadResult result = loaded
                .map(entry -> new LoadResult(
                        entry.value(),
                        entry.recoveredFromBackup(),
                        entry.repairPending()
                ))
                .orElseGet(() -> new LoadResult(WaypointData.empty(), false, false));
        initialized = true;
        writeBlocked = result.repairPending();
        return result;
    }

    public synchronized void save(WaypointData data) throws IOException {
        Objects.requireNonNull(data, "data");
        if (!initialized) {
            load();
        }
        if (writeBlocked) {
            throw new IOException("MMAP-WAYPOINT-RECOVERY-PENDING: verified backup is read-only until repair succeeds");
        }
        RecoveringJsonFile.save(file, codec.encodeBytes(data), MAX_FILE_BYTES, codec::decode);
        initialized = true;
    }

    public Path file() {
        return file;
    }
}
