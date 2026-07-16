package com.zoyluo.minecraftmap.persistence;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

public final class AtomicFileWriterVerification {
    private AtomicFileWriterVerification() {
    }

    public static void verifyAtomicMoveFallback() throws Exception {
        Path directory = Files.createTempDirectory("minecraft-map-atomic-move-");
        try {
            Path source = directory.resolve("source.bin");
            Path target = directory.resolve("target.bin");
            byte[] replacement = new byte[]{4, 5, 6};
            Files.write(source, replacement);
            Files.write(target, new byte[]{1, 2, 3});

            AtomicInteger attempts = new AtomicInteger();
            AtomicFileWriter.moveReplacing(source, target, (moveSource, moveTarget, options) -> {
                int attempt = attempts.getAndIncrement();
                if (attempt == 0) {
                    check(options.length == 2
                                    && options[0] == StandardCopyOption.ATOMIC_MOVE
                                    && options[1] == StandardCopyOption.REPLACE_EXISTING,
                            "first move attempt requests atomic replacement");
                    throw new AtomicMoveNotSupportedException(
                            moveSource.toString(),
                            moveTarget.toString(),
                            "deterministic verification"
                    );
                }
                check(options.length == 1 && options[0] == StandardCopyOption.REPLACE_EXISTING,
                        "fallback retries with ordinary replacement only");
                return Files.move(moveSource, moveTarget, options);
            });

            check(attempts.get() == 2, "unsupported atomic move performs exactly one fallback");
            check(!Files.exists(source), "successful fallback consumes the source");
            check(Arrays.equals(replacement, Files.readAllBytes(target)),
                    "fallback replaces the target with the validated source bytes");

            verifyFailedFallbackRestoresValidatedPrimary(directory);
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted((left, right) -> right.getNameCount() - left.getNameCount()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void verifyFailedFallbackRestoresValidatedPrimary(Path directory) throws Exception {
        Path target = directory.resolve("restore-target.bin");
        byte[] original = new byte[]{7, 8, 9};
        byte[] replacement = new byte[]{10, 11, 12};
        Files.write(target, original);

        AtomicInteger moves = new AtomicInteger();
        boolean failed = false;
        try {
            AtomicFileWriter.write(
                    target,
                    replacement,
                    16,
                    bytes -> checkBytes(bytes, replacement, "candidate validation"),
                    bytes -> checkBytes(bytes, original, "existing validation"),
                    (source, destination, options) -> {
                        int move = moves.getAndIncrement();
                        if (move == 1) {
                            throw new AtomicMoveNotSupportedException(
                                    source.toString(),
                                    destination.toString(),
                                    "deterministic replacement fallback"
                            );
                        }
                        if (move == 2) {
                            throw new IOException("deterministic fallback failure");
                        }
                        return Files.move(source, destination, options);
                    }
            );
        } catch (IOException expected) {
            failed = true;
        }

        check(failed, "failed non-atomic replacement is observable");
        check(moves.get() == 4, "failed replacement performs one backup move, two replacement attempts, and one restore");
        check(Arrays.equals(original, Files.readAllBytes(target)),
                "validated original is restored after the fallback replacement fails");
    }

    private static void checkBytes(byte[] actual, byte[] expected, String scenario) throws IOException {
        if (!Arrays.equals(actual, expected)) {
            throw new IOException("Failed scenario: " + scenario);
        }
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed scenario: " + scenario);
        }
    }
}
