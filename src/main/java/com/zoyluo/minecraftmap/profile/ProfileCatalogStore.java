package com.zoyluo.minecraftmap.profile;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;

public final class ProfileCatalogStore {
    private static final int MAX_FILE_BYTES = 256 * 1024;
    private static final String FILE_NAME = "catalog.json";

    public record LoadResult(ProfileCatalog catalog, boolean recoveredFromBackup, boolean repairPending) {
        public LoadResult {
            Objects.requireNonNull(catalog, "catalog");
        }
    }

    private final Path file;
    private final ProfileCatalogCodec codec;
    private JsonObject extensionFields = new JsonObject();
    private boolean initialized;
    private boolean writeBlocked;

    public ProfileCatalogStore(Path playerDirectory) {
        this.file = Objects.requireNonNull(playerDirectory, "playerDirectory")
                .toAbsolutePath()
                .normalize()
                .resolve(FILE_NAME);
        this.codec = new ProfileCatalogCodec();
    }

    public synchronized LoadResult loadOrCreate() throws IOException {
        var loaded = RecoveringJsonFile.load(file, MAX_FILE_BYTES, codec::decodeDocument);
        if (loaded.isEmpty()) {
            long now = Instant.now().toEpochMilli();
            ProfileCatalog initial = ProfileCatalog.initial(ProfileIdentity.newManualProfileId(), now);
            extensionFields = new JsonObject();
            initialized = true;
            writeBlocked = false;
            save(initial);
            return new LoadResult(initial, false, false);
        }
        var entry = loaded.orElseThrow();
        extensionFields = entry.value().extensionFields();
        initialized = true;
        writeBlocked = entry.repairPending();
        return new LoadResult(entry.value().catalog(), entry.recoveredFromBackup(), entry.repairPending());
    }

    public synchronized void save(ProfileCatalog catalog) throws IOException {
        Objects.requireNonNull(catalog, "catalog");
        if (!initialized) {
            loadOrCreate();
        }
        if (writeBlocked) {
            throw new IOException("MMAP-PROFILE-RECOVERY-PENDING: verified backup is read-only until repair succeeds");
        }
        RecoveringJsonFile.save(
                file,
                codec.encodeDocument(catalog, extensionFields),
                MAX_FILE_BYTES,
                codec::decodeDocument
        );
        initialized = true;
    }

    public Path file() {
        return file;
    }
}
