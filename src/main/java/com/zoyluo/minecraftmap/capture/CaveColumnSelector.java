package com.zoyluo.minecraftmap.capture;

/**
 * Selects a bounded cave-floor projection for one block column.
 *
 * <p>The active 16-block band remains authoritative. If it contains no walkable floor, one
 * additional band below may be projected only when the column stays vertically open into the
 * active band. This makes tall caverns readable without revealing a sealed cave below.</p>
 */
final class CaveColumnSelector {
    interface ColumnAccess {
        boolean isUsableSurface(int blockY);

        boolean isBlocking(int blockY);
    }

    record Result(int floorY, boolean blockingAboveWithinBand) {
    }

    private CaveColumnSelector() {
    }

    /** Returns {@code null} when this column has no floor visible from the active band. */
    static Result select(
            int bandMinimumY,
            int bandMaximumY,
            int worldBottomY,
            int worldTopY,
            ColumnAccess column
    ) {
        if (column == null) {
            throw new NullPointerException("column");
        }
        if (worldBottomY > worldTopY || bandMinimumY > bandMaximumY) {
            return null;
        }
        int minimumY = Math.max(worldBottomY, bandMinimumY);
        int maximumY = Math.min(worldTopY, bandMaximumY);
        if (minimumY > maximumY) {
            return null;
        }

        boolean blockingAbove = false;
        for (int blockY = maximumY; blockY >= minimumY; blockY--) {
            if (column.isUsableSurface(blockY)
                    && hasTwoBlocksOfHeadroom(blockY, worldTopY, column)) {
                return new Result(blockY, blockingAbove);
            }
            if (column.isBlocking(blockY)) {
                blockingAbove = true;
            }
        }

        // A projected lower floor must share one continuous open column with the active band.
        // Checking the first two band blocks establishes that connection; the descending scan
        // stops at the first blocker if it cannot serve as a walkable floor.
        if (minimumY + 1 > worldTopY
                || column.isBlocking(minimumY)
                || column.isBlocking(minimumY + 1)) {
            return null;
        }
        int projectionMinimumY = Math.max(
                worldBottomY,
                minimumY - CaptureCoordinates.HEIGHT_BAND
        );
        for (int blockY = minimumY - 1; blockY >= projectionMinimumY; blockY--) {
            if (column.isUsableSurface(blockY)
                    && hasTwoBlocksOfHeadroom(blockY, worldTopY, column)) {
                return new Result(blockY, blockingAbove);
            }
            if (column.isBlocking(blockY)) {
                return null;
            }
        }
        return null;
    }

    private static boolean hasTwoBlocksOfHeadroom(
            int floorY,
            int worldTopY,
            ColumnAccess column
    ) {
        return floorY <= worldTopY - 2
                && !column.isBlocking(floorY + 1)
                && !column.isBlocking(floorY + 2);
    }
}
