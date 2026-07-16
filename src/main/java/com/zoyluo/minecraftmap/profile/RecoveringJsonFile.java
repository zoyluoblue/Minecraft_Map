package com.zoyluo.minecraftmap.profile;

import com.zoyluo.minecraftmap.persistence.AtomicFileWriter;
import com.zoyluo.minecraftmap.persistence.BoundedFileReader;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class RecoveringJsonFile {
    @FunctionalInterface
    public interface Decoder<T> {
        T decode(byte[] bytes) throws IOException;
    }

    public record LoadResult<T>(T value, boolean recoveredFromBackup, boolean repairPending) {
        public LoadResult {
            Objects.requireNonNull(value, "value");
        }

        public LoadResult(T value, boolean recoveredFromBackup) {
            this(value, recoveredFromBackup, false);
        }
    }

    /**
     * A deliberately non-destructive recovery gate. The request contains only local paths and is
     * never suitable for player-facing text or logs. Calling {@link #confirmRebuild()} preserves
     * every remaining corrupt copy under a quarantine name; the caller may then retry the normal
     * load path, which creates defaults only after that explicit confirmation.
     */
    public static final class RecoveryRequest {
        private final Path primary;
        private final Path backup;
        private boolean completed;

        private RecoveryRequest(Path primary, Path backup) {
            this.primary = primary.toAbsolutePath().normalize();
            this.backup = backup.toAbsolutePath().normalize();
        }

        public synchronized void confirmRebuild() throws IOException {
            if (completed) {
                throw new IOException("MMAP-RECOVERY-REQUEST-ALREADY-COMPLETED");
            }
            ensureRegularFileOrMissing(primary);
            ensureRegularFileOrMissing(backup);
            quarantineForRebuild(primary);
            quarantineForRebuild(backup);
            completed = true;
        }
    }

    /** Raised only when data exists but neither the primary nor backup can be decoded. */
    public static final class RecoveryRequiredException extends IOException {
        private final transient RecoveryRequest recoveryRequest;

        private RecoveryRequiredException(
                RecoveryRequest recoveryRequest,
                IOException primaryFailure,
                IOException backupFailure
        ) {
            super("MMAP-RECOVERY-CONFIRMATION-REQUIRED");
            this.recoveryRequest = Objects.requireNonNull(recoveryRequest, "recoveryRequest");
            if (primaryFailure != null) {
                addSuppressed(primaryFailure);
            }
            if (backupFailure != null) {
                addSuppressed(backupFailure);
            }
        }

        public RecoveryRequest recoveryRequest() {
            return recoveryRequest;
        }
    }

    private RecoveringJsonFile() {
    }

    public static <T> Optional<LoadResult<T>> load(
            Path target,
            int maximumBytes,
            Decoder<T> decoder
    ) throws IOException {
        validateArguments(target, maximumBytes, decoder);
        ensureRegularFileOrMissing(target);
        Path backup = AtomicFileWriter.backupPath(target);
        ensureRegularFileOrMissing(backup);

        IOException primaryFailure = null;
        IOException backupFailure = null;
        boolean primaryExists = Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS);
        boolean backupExists = Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS);
        if (primaryExists) {
            try {
                return Optional.of(new LoadResult<>(
                        decoder.decode(BoundedFileReader.read(target, maximumBytes)),
                        false,
                        false
                ));
            } catch (UnsupportedDataVersionException unsupportedVersion) {
                throw unsupportedVersion;
            } catch (IOException failure) {
                primaryFailure = failure;
            }
        }

        if (backupExists) {
            try {
                byte[] backupBytes = BoundedFileReader.read(backup, maximumBytes);
                T recovered = decoder.decode(backupBytes);
                boolean repairPending = false;
                try {
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        quarantine(target);
                    }
                    AtomicFileWriter.write(
                            target,
                            backupBytes,
                            maximumBytes,
                            bytes -> decoder.decode(bytes)
                    );
                } catch (IOException repairFailure) {
                    // The verified backup remains the read-only source. Callers must block writes until repair.
                    repairPending = true;
                }
                return Optional.of(new LoadResult<>(recovered, true, repairPending));
            } catch (UnsupportedDataVersionException unsupportedVersion) {
                throw unsupportedVersion;
            } catch (IOException failure) {
                backupFailure = failure;
            }
        }

        if (primaryExists || backupExists) {
            throw new RecoveryRequiredException(
                    new RecoveryRequest(target, backup),
                    primaryFailure,
                    backupFailure
            );
        }
        return Optional.empty();
    }

    public static <T> void save(
            Path target,
            byte[] bytes,
            int maximumBytes,
            Decoder<T> decoder
    ) throws IOException {
        validateArguments(target, maximumBytes, decoder);
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length == 0 || bytes.length > maximumBytes) {
            throw new IOException("JSON data size is outside the supported range");
        }
        ensureRegularFileOrMissing(target);
        AtomicFileWriter.write(target, bytes, maximumBytes, candidate -> decoder.decode(candidate));
        Path backup = AtomicFileWriter.backupPath(target);
        ensureRegularFileOrMissing(backup);
        if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
            // Establish a same-content verified backup for the first successful save.
            AtomicFileWriter.write(target, bytes, maximumBytes, candidate -> decoder.decode(candidate));
        }
    }

    private static void validateArguments(Path target, int maximumBytes, Decoder<?> decoder) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(decoder, "decoder");
        if (maximumBytes <= 0) {
            throw new IllegalArgumentException("maximumBytes must be positive");
        }
    }

    private static void ensureRegularFileOrMissing(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Local data path is not a regular file");
        }
    }

    private static void quarantine(Path corrupt) throws IOException {
        Path quarantine = corrupt.resolveSibling(
                corrupt.getFileName() + ".corrupt-" + UUID.randomUUID()
        );
        try {
            Files.move(corrupt, quarantine, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(corrupt, quarantine);
        }
    }

    private static void quarantineForRebuild(Path corrupt) throws IOException {
        if (!Files.exists(corrupt, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path quarantine = corrupt.resolveSibling(
                corrupt.getFileName() + ".corrupt-rebuild-" + UUID.randomUUID()
        );
        try {
            Files.move(corrupt, quarantine, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(corrupt, quarantine);
        }
    }
}
