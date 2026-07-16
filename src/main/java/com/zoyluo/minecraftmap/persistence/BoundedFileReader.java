package com.zoyluo.minecraftmap.persistence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/** Reads a regular local file without following its final symbolic link and without unbounded allocation. */
public final class BoundedFileReader {
    private BoundedFileReader() {
    }

    public static byte[] read(Path path, int maximumBytes) throws IOException {
        Objects.requireNonNull(path, "path");
        if (maximumBytes <= 0) {
            throw new IllegalArgumentException("maximumBytes must be positive");
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Local data path is not a regular file: " + path.getFileName());
        }

        try (FileChannel channel = FileChannel.open(
                path,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
        )) {
            long size = channel.size();
            if (size <= 0 || size > maximumBytes) {
                throw new IOException("Local data file size is outside the supported range: " + size);
            }

            ByteBuffer buffer = ByteBuffer.allocate((int) size);
            while (buffer.hasRemaining()) {
                int read = channel.read(buffer);
                if (read < 0) {
                    throw new IOException("Local data file changed while it was being read");
                }
                if (read == 0) {
                    throw new IOException("Local data file read made no progress");
                }
            }

            ByteBuffer trailing = ByteBuffer.allocate(1);
            if (channel.read(trailing) >= 0 || channel.size() != size) {
                throw new IOException("Local data file changed while it was being read");
            }
            return buffer.array();
        } catch (UnsupportedOperationException unsupportedNoFollow) {
            throw new IOException("File system does not support safe no-follow reads", unsupportedNoFollow);
        }
    }
}
