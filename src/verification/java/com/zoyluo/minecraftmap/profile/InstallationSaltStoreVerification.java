package com.zoyluo.minecraftmap.profile;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;

/** Package-local constructor coverage kept out of the shipped artifact. */
public final class InstallationSaltStoreVerification {
    private InstallationSaltStoreVerification() {
    }

    public static IOException heldLockFailure(Path root) throws IOException {
        Files.createDirectories(root);
        Path lockPath = root.resolve(".installation-salt.lock");
        try (FileChannel holder = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
        ); FileLock held = holder.tryLock()) {
            if (held == null) {
                throw new AssertionError("Verification could not acquire the installation salt lock");
            }
            try {
                new InstallationSaltStore(root, new SecureRandom(), 0).loadOrCreate();
            } catch (IOException expected) {
                return expected;
            }
            throw new AssertionError("Contended installation salt access did not fail at its deadline");
        }
    }
}
