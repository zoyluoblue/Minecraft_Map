package com.zoyluo.minecraftmap.profile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

public final class InstallationSaltStore {
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_FILE_BYTES = 4 * 1024;
    private static final String FILE_NAME = "installation-salt.json";
    private static final String LOCK_FILE_NAME = ".installation-salt.lock";
    static final String LOCK_TIMEOUT_ERROR = "MMAP-INSTALLATION-SALT-LOCK-TIMEOUT";
    private static final String LOCK_INTERRUPTED_ERROR = "MMAP-INSTALLATION-SALT-LOCK-INTERRUPTED";
    private static final long DEFAULT_LOCK_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long MAXIMUM_LOCK_RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final Set<PosixFilePermission> OWNER_ONLY = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private final Path root;
    private final SecureRandom secureRandom;
    private final long lockTimeoutNanos;

    public InstallationSaltStore(Path root) {
        this(root, new SecureRandom(), DEFAULT_LOCK_TIMEOUT_NANOS);
    }

    InstallationSaltStore(Path root, SecureRandom secureRandom) {
        this(root, secureRandom, DEFAULT_LOCK_TIMEOUT_NANOS);
    }

    InstallationSaltStore(Path root, SecureRandom secureRandom, long lockTimeoutNanos) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom");
        if (lockTimeoutNanos < 0) {
            throw new IllegalArgumentException("lockTimeoutNanos must not be negative");
        }
        this.lockTimeoutNanos = lockTimeoutNanos;
    }

    public InstallationSalt loadOrCreate() throws IOException {
        Files.createDirectories(root);
        Path lockPath = root.resolve(LOCK_FILE_NAME);
        try (FileChannel channel = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
        )) {
            restrictOwnerOnly(lockPath);
            try (FileLock lock = acquireLock(channel, lockTimeoutNanos)) {
                if (!lock.isValid()) {
                    throw new IOException("Could not acquire the installation salt lock");
                }
                Path saltPath = root.resolve(FILE_NAME);
                var loaded = RecoveringJsonFile.load(saltPath, MAX_FILE_BYTES, this::decode);
                if (loaded.isPresent()) {
                    restrictOwnerOnly(saltPath);
                    restrictOwnerOnly(com.zoyluo.minecraftmap.persistence.AtomicFileWriter.backupPath(saltPath));
                    return loaded.orElseThrow().value();
                }

                byte[] bytes = new byte[InstallationSalt.BYTE_LENGTH];
                secureRandom.nextBytes(bytes);
                InstallationSalt salt = new InstallationSalt(bytes);
                RecoveringJsonFile.save(saltPath, encode(salt), MAX_FILE_BYTES, this::decode);
                restrictOwnerOnly(saltPath);
                restrictOwnerOnly(com.zoyluo.minecraftmap.persistence.AtomicFileWriter.backupPath(saltPath));
                return RecoveringJsonFile.load(saltPath, MAX_FILE_BYTES, this::decode)
                        .orElseThrow(() -> new IOException("Installation salt disappeared after creation"))
                        .value();
            }
        }
    }

    private static FileLock acquireLock(FileChannel channel, long timeoutNanos) throws IOException {
        long deadline = System.nanoTime() + timeoutNanos;
        boolean firstAttempt = true;
        while (firstAttempt || deadline - System.nanoTime() > 0) {
            firstAttempt = false;
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (OverlappingFileLockException unavailableInThisJvm) {
                // Another store in this JVM owns the process-wide lock. Retry only until the deadline.
            }

            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException(LOCK_INTERRUPTED_ERROR);
            }
            LockSupport.parkNanos(Math.min(remaining, MAXIMUM_LOCK_RETRY_NANOS));
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException(LOCK_INTERRUPTED_ERROR);
            }
        }
        throw new IOException(LOCK_TIMEOUT_ERROR);
    }

    private byte[] encode(InstallationSalt salt) {
        JsonObject object = new JsonObject();
        object.addProperty("schemaVersion", SCHEMA_VERSION);
        object.addProperty("salt", Base64.getEncoder().encodeToString(salt.copyBytes()));
        return object.toString().getBytes(StandardCharsets.UTF_8);
    }

    private InstallationSalt decode(byte[] bytes) throws IOException {
        try {
            JsonObject object = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!object.has("schemaVersion") || object.get("schemaVersion").getAsInt() != SCHEMA_VERSION) {
                int actual = object.has("schemaVersion")
                        ? object.get("schemaVersion").getAsInt()
                        : Integer.MIN_VALUE;
                throw new UnsupportedDataVersionException("installation salt", actual, SCHEMA_VERSION);
            }
            if (!object.has("salt") || !object.get("salt").isJsonPrimitive()) {
                throw new IOException("Installation salt is missing");
            }
            byte[] decoded = Base64.getDecoder().decode(object.get("salt").getAsString());
            return new InstallationSalt(decoded);
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException exception) {
            throw new IOException("Installation salt file is invalid", exception);
        }
    }

    private static void restrictOwnerOnly(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_ONLY);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows and some mounted file systems do not expose POSIX permissions.
        }
    }
}
