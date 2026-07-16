package com.zoyluo.minecraftmap.config;

import com.google.gson.JsonObject;
import com.zoyluo.minecraftmap.profile.RecoveringJsonFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

public final class MapConfigStore {
    private static final int MAX_FILE_BYTES = 256 * 1024;
    private static final String FILE_NAME = "config.json";
    private static final String REVISION_FIELD = "_minecraftMapScopeRevision";

    public record LoadResult(MapConfig config, boolean recoveredFromBackup, boolean repairPending) {
        public LoadResult {
            Objects.requireNonNull(config, "config");
        }

        public LoadResult(MapConfig config, boolean recoveredFromBackup) {
            this(config, recoveredFromBackup, false);
        }
    }

    private final Path file;
    private final MapConfigCodec codec;
    private JsonObject extensionFields = new JsonObject();
    private volatile String revisionToken;
    private boolean initialized;
    private boolean writeBlocked;

    public MapConfigStore(Path profileDirectory) {
        this(profileDirectory, new MapConfigCodec());
    }

    MapConfigStore(Path profileDirectory, MapConfigCodec codec) {
        Path directory = Objects.requireNonNull(profileDirectory, "profileDirectory")
                .toAbsolutePath()
                .normalize();
        this.file = directory.resolve(FILE_NAME);
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    public synchronized LoadResult load() throws IOException {
        var loaded = RecoveringJsonFile.load(file, MAX_FILE_BYTES, codec::decodeDocument);
        if (loaded.isEmpty()) {
            extensionFields = new JsonObject();
            revisionToken = null;
            initialized = true;
            writeBlocked = false;
            return new LoadResult(MapConfig.defaults(), false, false);
        }
        var loadedDocument = loaded.orElseThrow();
        MapConfigCodec.DecodedConfig document = loadedDocument.value();
        extensionFields = document.extensionFields();
        revisionToken = revision(extensionFields).orElse(null);
        initialized = true;
        writeBlocked = loadedDocument.repairPending();
        return new LoadResult(
                document.config(),
                loadedDocument.recoveredFromBackup(),
                loadedDocument.repairPending()
        );
    }

    public synchronized void save(MapConfig config) throws IOException {
        saveInternal(config, null, false);
    }

    public synchronized void saveWithRevision(MapConfig config, String revision) throws IOException {
        saveInternal(config, requireRevision(revision), true);
    }

    public Optional<String> revisionToken() {
        return Optional.ofNullable(revisionToken);
    }

    private void saveInternal(MapConfig config, String revision, boolean replaceRevision) throws IOException {
        Objects.requireNonNull(config, "config");
        if (!initialized) {
            load();
        }
        if (writeBlocked) {
            throw new IOException("MMAP-CONFIG-RECOVERY-PENDING: verified backup is read-only until repair succeeds");
        }
        if (replaceRevision) {
            extensionFields.addProperty(REVISION_FIELD, revision);
        }
        byte[] bytes = codec.encodeDocument(config, extensionFields);
        RecoveringJsonFile.save(file, bytes, MAX_FILE_BYTES, codec::decodeDocument);
        if (replaceRevision) {
            revisionToken = revision;
        }
        initialized = true;
    }

    public Path file() {
        return file;
    }

    private static Optional<String> revision(JsonObject extensions) throws IOException {
        if (!extensions.has(REVISION_FIELD)) {
            return Optional.empty();
        }
        if (!extensions.get(REVISION_FIELD).isJsonPrimitive()
                || !extensions.get(REVISION_FIELD).getAsJsonPrimitive().isString()) {
            throw new IOException("Config scope revision is invalid");
        }
        try {
            return Optional.of(requireRevision(extensions.get(REVISION_FIELD).getAsString()));
        } catch (IllegalArgumentException failure) {
            throw new IOException("Config scope revision is invalid", failure);
        }
    }

    private static String requireRevision(String revision) {
        Objects.requireNonNull(revision, "revision");
        if (revision.isBlank() || revision.length() > 128) {
            throw new IllegalArgumentException("revision is invalid");
        }
        for (int index = 0; index < revision.length(); index++) {
            char character = revision.charAt(index);
            if (!(character >= 'a' && character <= 'z')
                    && !(character >= 'A' && character <= 'Z')
                    && !(character >= '0' && character <= '9')
                    && character != '-' && character != '_' && character != '.') {
                throw new IllegalArgumentException("revision is invalid");
            }
        }
        return revision;
    }
}
