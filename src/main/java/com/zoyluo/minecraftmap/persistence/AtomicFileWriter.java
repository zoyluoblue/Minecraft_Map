package com.zoyluo.minecraftmap.persistence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.UUID;

public final class AtomicFileWriter {
    @FunctionalInterface
    public interface Validator {
        void validate(byte[] bytes) throws IOException;
    }

    @FunctionalInterface
    interface MoveOperation {
        Path move(Path source, Path target, CopyOption... options) throws IOException;
    }

    private AtomicFileWriter() {
    }

    public static void write(Path target, byte[] bytes, int maximumBytes, Validator validator) throws IOException {
        write(target, bytes, maximumBytes, validator, validator);
    }

    public static void write(
            Path target,
            byte[] bytes,
            int maximumBytes,
            Validator candidateValidator,
            Validator existingValidator
    ) throws IOException {
        write(target, bytes, maximumBytes, candidateValidator, existingValidator, Files::move);
    }

    static void write(
            Path target,
            byte[] bytes,
            int maximumBytes,
            Validator candidateValidator,
            Validator existingValidator,
            MoveOperation move
    ) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(bytes, "bytes");
        Objects.requireNonNull(candidateValidator, "candidateValidator");
        Objects.requireNonNull(existingValidator, "existingValidator");
        Objects.requireNonNull(move, "move");
        if (maximumBytes <= 0) {
            throw new IllegalArgumentException("maximumBytes must be positive");
        }
        if (bytes.length == 0 || bytes.length > maximumBytes) {
            throw new IOException("Atomic data size is outside the supported range");
        }
        Path directory = target.toAbsolutePath().getParent();
        if (directory == null) {
            throw new IOException("Target has no parent directory: " + target);
        }
        Files.createDirectories(directory);

        Path backup = backupPath(target);
        ensureRegularFileOrMissing(target);
        ensureRegularFileOrMissing(backup);
        validateExistingBackup(backup, maximumBytes, existingValidator);

        Path temporary = directory.resolve(target.getFileName() + ".tmp-" + UUID.randomUUID());
        boolean movedOriginal = false;
        boolean quarantinedOriginal = false;
        try {
            try (FileChannel channel = FileChannel.open(
                    temporary,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
            )) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            candidateValidator.validate(BoundedFileReader.read(temporary, maximumBytes));

            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                boolean originalValid = true;
                try {
                    existingValidator.validate(BoundedFileReader.read(target, maximumBytes));
                } catch (UnsupportedDataVersionException unsupportedVersion) {
                    throw unsupportedVersion;
                } catch (IOException invalidOriginal) {
                    originalValid = false;
                }
                if (originalValid) {
                    moveReplacing(target, backup, move);
                    movedOriginal = true;
                } else {
                    Path corrupt = directory.resolve(target.getFileName() + ".corrupt-" + UUID.randomUUID());
                    moveReplacing(target, corrupt, move);
                    quarantinedOriginal = true;
                }
            }
            moveReplacing(temporary, target, move);
            forceDirectory(directory);
        } catch (IOException failure) {
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                    && (movedOriginal || quarantinedOriginal)
                    && Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    moveReplacing(backup, target, move);
                } catch (IOException restoreFailure) {
                    failure.addSuppressed(restoreFailure);
                }
            }
            throw failure;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static Path backupPath(Path target) {
        return target.resolveSibling(target.getFileName() + ".bak");
    }

    public static void moveReplacing(Path source, Path target) throws IOException {
        moveReplacing(source, target, Files::move);
    }

    static void moveReplacing(Path source, Path target, MoveOperation move) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(move, "move");
        try {
            move.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
            );
        } catch (AtomicMoveNotSupportedException unsupported) {
            move.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void validateExistingBackup(
            Path backup,
            int maximumBytes,
            Validator existingValidator
    ) throws IOException {
        if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            existingValidator.validate(BoundedFileReader.read(backup, maximumBytes));
        } catch (UnsupportedDataVersionException unsupportedVersion) {
            // A backup from a newer writer is authoritative evidence that this writer must stop.
            // In particular, never replace it merely because the current primary still decodes.
            throw unsupportedVersion;
        } catch (IOException invalidBackup) {
            // A corrupt/invalid backup may be replaced by a validated current primary. The normal
            // write transaction below still validates that primary before moving it over backup.
        }
    }

    private static void ensureRegularFileOrMissing(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Local data path is not a regular file: " + path.getFileName());
        }
    }

    private static void forceDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException ignored) {
            // Directory fsync is not supported consistently across platforms.
        }
    }
}
