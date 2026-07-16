package com.zoyluo.minecraftmap.profile;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;

public final class InstallationSalt {
    public static final int BYTE_LENGTH = 32;

    private final byte[] bytes;

    public InstallationSalt(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length != BYTE_LENGTH) {
            throw new IllegalArgumentException("Installation salt must contain exactly " + BYTE_LENGTH + " bytes");
        }
        this.bytes = bytes.clone();
    }

    public byte[] copyBytes() {
        return bytes.clone();
    }

    @Override
    public boolean equals(Object other) {
        return this == other
                || other instanceof InstallationSalt salt
                && MessageDigest.isEqual(bytes, salt.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return "InstallationSalt[redacted]";
    }
}
