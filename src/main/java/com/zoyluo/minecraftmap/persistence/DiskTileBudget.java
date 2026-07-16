package com.zoyluo.minecraftmap.persistence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Applies a bounded, tile-only disk budget. It never traverses symbolic links. */
public final class DiskTileBudget {
    private static final int MAXIMUM_SCANNED_ENTRIES = 65_536;

    private DiskTileBudget() {
    }

    public static Result enforce(Path tileRoot, long maximumBytes) throws IOException {
        if (maximumBytes < 16L * 1024L * 1024L) {
            throw new IllegalArgumentException("Tile disk budget must be at least 16 MiB");
        }
        if (!Files.isDirectory(tileRoot, LinkOption.NOFOLLOW_LINKS)) {
            return new Result(0L, 0L, 0);
        }

        Map<Path, FileGroup> groups = new HashMap<>();
        try (var paths = Files.walk(tileRoot)) {
            var iterator = paths.iterator();
            int scannedEntries = 0;
            while (iterator.hasNext()) {
                Path path = iterator.next();
                scannedEntries++;
                if (scannedEntries > MAXIMUM_SCANNED_ENTRIES) {
                    throw new IOException("Tile disk scan exceeded the safety limit of "
                            + MAXIMUM_SCANNED_ENTRIES + " entries");
                }
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && isManagedTileFile(path)) {
                    add(groups, path);
                }
            }
        } catch (UncheckedIOException traversalFailure) {
            // Files.walk reports a directory disappearing during iteration as an unchecked
            // wrapper. Normalize it into this API's checked I/O contract so the bounded writer
            // reports the failure without terminating its daemon thread.
            throw traversalFailure.getCause();
        }
        List<FileGroup> ordered = new ArrayList<>(groups.values());
        long initial = ordered.stream().mapToLong(FileGroup::bytes).sum();
        if (initial <= maximumBytes) {
            return new Result(initial, initial, 0);
        }

        ordered.sort(Comparator
                .comparingInt(FileGroup::evictionPriority)
                .thenComparing(FileGroup::lastAccess)
                .thenComparing(group -> group.base().toString()));
        long remaining = initial;
        int deletedGroups = 0;
        for (FileGroup group : ordered) {
            if (remaining <= maximumBytes) {
                break;
            }
            for (Path member : group.members()) {
                Files.deleteIfExists(member);
            }
            remaining -= group.bytes();
            deletedGroups++;
        }
        return new Result(initial, Math.max(0L, remaining), deletedGroups);
    }

    public static void touch(Path path) {
        try {
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
            }
        } catch (IOException ignored) {
            // Access-time bookkeeping must never make a valid tile unreadable.
        }
    }

    private static boolean isManagedTileFile(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".mmt") || name.endsWith(".mmt.bak")
                || name.endsWith(".lod") || name.endsWith(".lod.bak");
    }

    private static void add(Map<Path, FileGroup> groups, Path path) {
        String name = path.getFileName().toString();
        Path base = name.endsWith(".bak")
                ? path.resolveSibling(name.substring(0, name.length() - 4))
                : path;
        groups.computeIfAbsent(base, FileGroup::new).add(path);
    }

    private static final class FileGroup {
        private final Path base;
        private final List<Path> members = new ArrayList<>(2);
        private long bytes;
        private FileTime lastAccess = FileTime.fromMillis(0L);

        private FileGroup(Path base) {
            this.base = base;
        }

        private void add(Path path) {
            try {
                members.add(path);
                bytes += Files.size(path);
                FileTime modified = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS);
                if (modified.compareTo(lastAccess) > 0) {
                    lastAccess = modified;
                }
            } catch (IOException ignored) {
                // A disappearing file contributes nothing and is skipped on deletion.
            }
        }

        private int evictionPriority() {
            String normalized = base.toString().replace('\\', '/');
            if (normalized.endsWith(".lod")) {
                return 0;
            }
            if (normalized.contains("/cave_")) {
                return 1;
            }
            return 2;
        }

        private Path base() {
            return base;
        }

        private List<Path> members() {
            return members;
        }

        private long bytes() {
            return bytes;
        }

        private FileTime lastAccess() {
            return lastAccess;
        }
    }

    public record Result(long initialBytes, long remainingBytes, int deletedGroups) {
    }
}
