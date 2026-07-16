package com.zoyluo.minecraftmap.persistence;

import java.io.IOException;
import java.util.Objects;

/** Signals valid version metadata that this build must never replace or downgrade. */
public final class UnsupportedDataVersionException extends IOException {
    private final String dataType;
    private final int actualVersion;
    private final int supportedVersion;

    public UnsupportedDataVersionException(String dataType, int actualVersion, int supportedVersion) {
        super("Unsupported " + Objects.requireNonNull(dataType, "dataType")
                + " schema: " + actualVersion + " (supported: " + supportedVersion + ")");
        this.dataType = dataType;
        this.actualVersion = actualVersion;
        this.supportedVersion = supportedVersion;
    }

    public String dataType() {
        return dataType;
    }

    public int actualVersion() {
        return actualVersion;
    }

    public int supportedVersion() {
        return supportedVersion;
    }
}
