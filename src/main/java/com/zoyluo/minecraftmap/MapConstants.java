package com.zoyluo.minecraftmap;

public final class MapConstants {
    public static final String MOD_ID = "minecraft_map";
    public static final int TILE_SIZE = 256;
    public static final int TILE_PIXELS = TILE_SIZE * TILE_SIZE;
    public static final int TILE_SCHEMA_VERSION = 1;
    public static final int CAVE_RETENTION_SCHEMA_VERSION = 1;
    public static final int CONFIG_SCHEMA_VERSION = 1;
    public static final int WAYPOINT_SCHEMA_VERSION = 1;
    public static final long DEFAULT_CACHE_BYTES = 512L * 1024L * 1024L;
    public static final long DEFAULT_ACTIVE_BYTES = 128L * 1024L * 1024L;
    public static final int DEFAULT_RADAR_RANGE = 64;
    public static final int MIN_RADAR_RANGE = 16;
    public static final int MAX_RADAR_RANGE = 128;
    public static final int MAX_CAVE_LAYERS_PER_CHUNK = 8;

    private MapConstants() {
    }
}
