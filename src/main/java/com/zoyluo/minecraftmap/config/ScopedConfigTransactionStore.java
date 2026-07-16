package com.zoyluo.minecraftmap.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.zoyluo.minecraftmap.profile.RecoveringJsonFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable per-profile intent for one logical global/server/profile configuration commit.
 *
 * <p>The committed marker is retained instead of deleted. Its primary copy therefore always
 * wins over a backup containing the preceding pending state, while a recovered pending copy can
 * be replayed idempotently after a crash between scope-file replacements.</p>
 */
public final class ScopedConfigTransactionStore {
    private static final int MAX_FILE_BYTES = 256 * 1024;
    private static final String FILE_NAME = "config-transaction.json";
    private static final String STATE_FIELD = "_minecraftMapTransactionState";
    private static final String ID_FIELD = "_minecraftMapTransactionId";
    private static final String BASE_GLOBAL_REVISION_FIELD = "_minecraftMapBaseGlobalRevision";
    private static final String BASE_SERVER_REVISION_FIELD = "_minecraftMapBaseServerRevision";
    private static final String BASE_PROFILE_REVISION_FIELD = "_minecraftMapBaseProfileRevision";
    private static final String PENDING = "pending";
    private static final String COMMITTED = "committed";

    public record Transaction(
            MapConfig config,
            boolean pending,
            Optional<String> transactionId,
            Optional<String> baseGlobalRevision,
            Optional<String> baseServerRevision,
            Optional<String> baseProfileRevision
    ) {
        public Transaction {
            Objects.requireNonNull(config, "config");
            transactionId = requireOptionalRevision(transactionId, "transactionId");
            baseGlobalRevision = requireOptionalRevision(baseGlobalRevision, "baseGlobalRevision");
            baseServerRevision = requireOptionalRevision(baseServerRevision, "baseServerRevision");
            baseProfileRevision = requireOptionalRevision(baseProfileRevision, "baseProfileRevision");
            if (transactionId.isEmpty() && (baseGlobalRevision.isPresent()
                    || baseServerRevision.isPresent() || baseProfileRevision.isPresent())) {
                throw new IllegalArgumentException("Legacy transactions cannot carry base revisions");
            }
        }

        public static Transaction pending(
                MapConfig config,
                Optional<String> baseGlobalRevision,
                Optional<String> baseServerRevision,
                Optional<String> baseProfileRevision
        ) {
            return new Transaction(
                    config,
                    true,
                    Optional.of(UUID.randomUUID().toString()),
                    baseGlobalRevision,
                    baseServerRevision,
                    baseProfileRevision
            );
        }

        public Transaction committed() {
            return new Transaction(
                    config,
                    false,
                    transactionId,
                    baseGlobalRevision,
                    baseServerRevision,
                    baseProfileRevision
            );
        }
    }

    public record LoadResult(Optional<Transaction> transaction, boolean repairPending) {
        public LoadResult {
            transaction = Objects.requireNonNull(transaction, "transaction");
        }
    }

    private final Path file;
    private final MapConfigCodec codec = new MapConfigCodec();
    private boolean initialized;
    private boolean writeBlocked;

    public ScopedConfigTransactionStore(Path profileDirectory) {
        file = Objects.requireNonNull(profileDirectory, "profileDirectory")
                .toAbsolutePath()
                .normalize()
                .resolve(FILE_NAME);
    }

    public synchronized LoadResult load() throws IOException {
        var loaded = RecoveringJsonFile.load(file, MAX_FILE_BYTES, this::decode);
        initialized = true;
        if (loaded.isEmpty()) {
            writeBlocked = false;
            return new LoadResult(Optional.empty(), false);
        }
        var document = loaded.orElseThrow();
        writeBlocked = document.repairPending();
        return new LoadResult(Optional.of(document.value()), document.repairPending());
    }

    public synchronized void savePending(Transaction transaction) throws IOException {
        Objects.requireNonNull(transaction, "transaction");
        if (!transaction.pending()) {
            throw new IllegalArgumentException("Pending transaction required");
        }
        save(transaction);
    }

    public synchronized void markCommitted(Transaction transaction) throws IOException {
        Objects.requireNonNull(transaction, "transaction");
        save(transaction.committed());
    }

    /** Compatibility helper for pre-token verification fixtures. */
    public synchronized void savePending(MapConfig config) throws IOException {
        save(new Transaction(
                config,
                true,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()
        ));
    }

    /** Compatibility helper for pre-token verification fixtures. */
    public synchronized void markCommitted(MapConfig config) throws IOException {
        save(new Transaction(
                config,
                false,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()
        ));
    }

    public Path file() {
        return file;
    }

    private void save(Transaction transaction) throws IOException {
        Objects.requireNonNull(transaction, "transaction");
        if (!initialized) {
            load();
        }
        if (writeBlocked) {
            throw new IOException("MMAP-CONFIG-TRANSACTION-RECOVERY-PENDING");
        }
        JsonObject extensions = new JsonObject();
        extensions.addProperty(STATE_FIELD, transaction.pending() ? PENDING : COMMITTED);
        transaction.transactionId().ifPresent(value -> extensions.addProperty(ID_FIELD, value));
        transaction.baseGlobalRevision().ifPresent(value ->
                extensions.addProperty(BASE_GLOBAL_REVISION_FIELD, value));
        transaction.baseServerRevision().ifPresent(value ->
                extensions.addProperty(BASE_SERVER_REVISION_FIELD, value));
        transaction.baseProfileRevision().ifPresent(value ->
                extensions.addProperty(BASE_PROFILE_REVISION_FIELD, value));
        byte[] bytes = codec.encodeDocument(transaction.config(), extensions);
        RecoveringJsonFile.save(file, bytes, MAX_FILE_BYTES, this::decode);
    }

    private Transaction decode(byte[] bytes) throws IOException {
        try {
            JsonObject root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!root.has(STATE_FIELD) || !root.get(STATE_FIELD).isJsonPrimitive()) {
                throw new IOException("Config transaction state is missing");
            }
            String state = root.get(STATE_FIELD).getAsString();
            if (!PENDING.equals(state) && !COMMITTED.equals(state)) {
                throw new IOException("Config transaction state is unsupported");
            }
            Optional<String> transactionId = optionalRevision(root, ID_FIELD);
            return new Transaction(
                    codec.decodeDocument(bytes).config(),
                    PENDING.equals(state),
                    transactionId,
                    transactionId.isPresent() ? optionalRevision(root, BASE_GLOBAL_REVISION_FIELD) : Optional.empty(),
                    transactionId.isPresent() ? optionalRevision(root, BASE_SERVER_REVISION_FIELD) : Optional.empty(),
                    transactionId.isPresent() ? optionalRevision(root, BASE_PROFILE_REVISION_FIELD) : Optional.empty()
            );
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException failure) {
            throw new IOException("Config transaction JSON is invalid", failure);
        }
    }

    private static Optional<String> optionalRevision(JsonObject root, String field) throws IOException {
        if (!root.has(field)) {
            return Optional.empty();
        }
        if (!root.get(field).isJsonPrimitive() || !root.get(field).getAsJsonPrimitive().isString()) {
            throw new IOException("Config transaction revision is invalid");
        }
        try {
            return requireOptionalRevision(Optional.of(root.get(field).getAsString()), field);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Config transaction revision is invalid", failure);
        }
    }

    private static Optional<String> requireOptionalRevision(Optional<String> revision, String field) {
        Objects.requireNonNull(revision, field);
        revision.ifPresent(value -> {
            if (value.isBlank() || value.length() > 128) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (!(character >= 'a' && character <= 'z')
                        && !(character >= 'A' && character <= 'Z')
                        && !(character >= '0' && character <= '9')
                        && character != '-' && character != '_' && character != '.') {
                    throw new IllegalArgumentException(field + " is invalid");
                }
            }
        });
        return revision;
    }
}
