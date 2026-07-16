package com.zoyluo.minecraftmap.capture;

public final class CaptureCoordinates {
    public static final int CHUNK_WIDTH = 16;
    public static final int HEIGHT_BAND = 16;

    private CaptureCoordinates() {
    }

    public static int chunkOrigin(int chunkCoordinate) {
        return Math.multiplyExact(chunkCoordinate, CHUNK_WIDTH);
    }

    public static int localBlock(int blockCoordinate) {
        return Math.floorMod(blockCoordinate, CHUNK_WIDTH);
    }

    public static int bandIndex(int blockY) {
        return Math.floorDiv(blockY, HEIGHT_BAND);
    }

    public static int bandMinimumY(int bandIndex) {
        return Math.multiplyExact(bandIndex, HEIGHT_BAND);
    }

    public static int bandMaximumY(int bandIndex) {
        return Math.addExact(bandMinimumY(bandIndex), HEIGHT_BAND - 1);
    }
}
