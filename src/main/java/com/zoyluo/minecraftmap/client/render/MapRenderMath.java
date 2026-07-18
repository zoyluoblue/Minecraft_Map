package com.zoyluo.minecraftmap.client.render;

/** Pure geometry shared by the map screens and deterministic verification. */
public final class MapRenderMath {
    private static final double FULL_TURN_DEGREES = 360.0D;
    private static final double SQUARE_ROTATION_OVERSCAN = Math.sqrt(2.0D);
    public static final double MAX_WORLD_MAP_DIAMETER_BLOCKS = 10_000.0D;

    private MapRenderMath() {
    }

    /**
     * Returns the uniform texture-to-screen scale that covers the requested viewport without
     * stretching either axis. Any excess is expected to be clipped symmetrically by the caller.
     */
    public static double uniformCoverScale(
            int viewportWidth,
            int viewportHeight,
            int textureWidth,
            int textureHeight
    ) {
        requirePositive(viewportWidth, "viewportWidth");
        requirePositive(viewportHeight, "viewportHeight");
        requirePositive(textureWidth, "textureWidth");
        requirePositive(textureHeight, "textureHeight");
        return Math.max(
                (double) viewportWidth / textureWidth,
                (double) viewportHeight / textureHeight
        );
    }

    /** Maximum logical screen scale that keeps the backing texture within its sampling budget. */
    public static double maximumLogicalBlocksPerPixel(
            double textureToScreenScale,
            double maximumTextureBlocksPerPixel
    ) {
        requireFinitePositive(textureToScreenScale, "textureToScreenScale");
        requireFinitePositive(maximumTextureBlocksPerPixel, "maximumTextureBlocksPerPixel");
        return maximumTextureBlocksPerPixel / textureToScreenScale;
    }

    public static double clampLogicalBlocksPerPixel(
            double requestedBlocksPerPixel,
            double textureToScreenScale,
            double maximumTextureBlocksPerPixel
    ) {
        requireFinitePositive(requestedBlocksPerPixel, "requestedBlocksPerPixel");
        return Math.min(
                requestedBlocksPerPixel,
                maximumLogicalBlocksPerPixel(textureToScreenScale, maximumTextureBlocksPerPixel)
        );
    }

    /**
     * Returns the largest scale that keeps the viewport's longest visible axis within the supplied
     * block diameter. Using the longest axis makes the limit stable for square, portrait, widescreen,
     * and ultrawide map layouts.
     */
    public static double maximumBlocksPerPixelForDiameter(
            int viewportWidth,
            int viewportHeight,
            double maximumDiameterBlocks
    ) {
        requirePositive(viewportWidth, "viewportWidth");
        requirePositive(viewportHeight, "viewportHeight");
        requireFinitePositive(maximumDiameterBlocks, "maximumDiameterBlocks");
        return maximumDiameterBlocks / Math.max(viewportWidth, viewportHeight);
    }

    /** Top-to-bottom logarithmic position: 0 is most zoomed in, 1 is most zoomed out. */
    public static double zoomSliderPosition(
            double blocksPerPixel,
            double minimumBlocksPerPixel,
            double maximumBlocksPerPixel
    ) {
        requireZoomRange(minimumBlocksPerPixel, maximumBlocksPerPixel);
        requireFinitePositive(blocksPerPixel, "blocksPerPixel");
        double clamped = clamp(blocksPerPixel, minimumBlocksPerPixel, maximumBlocksPerPixel);
        return Math.log(clamped / minimumBlocksPerPixel)
                / Math.log(maximumBlocksPerPixel / minimumBlocksPerPixel);
    }

    /** Inverse of {@link #zoomSliderPosition(double, double, double)}. */
    public static double blocksPerPixelAtZoomSliderPosition(
            double position,
            double minimumBlocksPerPixel,
            double maximumBlocksPerPixel
    ) {
        requireZoomRange(minimumBlocksPerPixel, maximumBlocksPerPixel);
        if (!Double.isFinite(position)) {
            throw new IllegalArgumentException("position must be finite");
        }
        double normalized = clamp(position, 0.0D, 1.0D);
        return minimumBlocksPerPixel
                * Math.pow(maximumBlocksPerPixel / minimumBlocksPerPixel, normalized);
    }

    /** Rotation applied to a north-up texture so the player's heading points up. */
    public static double playerUpMapRotationDegrees(double playerYawDegrees) {
        requireFinite(playerYawDegrees, "playerYawDegrees");
        return normalizeDegrees(180.0D - playerYawDegrees);
    }

    /** Rotation applied to an up-facing glyph on a north-fixed map. */
    public static double northFixedArrowRotationDegrees(double playerYawDegrees) {
        requireFinite(playerYawDegrees, "playerYawDegrees");
        return normalizeDegrees(180.0D + playerYawDegrees);
    }

    /** Rotation for a heading glyph after the map itself has been rotated in screen space. */
    public static double mapAlignedArrowRotationDegrees(double entityYawDegrees, double mapRotationDegrees) {
        requireFinite(mapRotationDegrees, "mapRotationDegrees");
        return normalizeDegrees(northFixedArrowRotationDegrees(entityYawDegrees) + mapRotationDegrees);
    }

    /**
     * Returns a same-parity square large enough to cover every rotation of the visible square.
     * Matching parity keeps the overscanned square and visible square on the same pixel center.
     */
    public static int squareOverscanPixels(int visibleSize) {
        requirePositive(visibleSize, "visibleSize");
        int result = (int) Math.ceil(visibleSize * SQUARE_ROTATION_OVERSCAN);
        if ((result - visibleSize & 1) != 0) {
            result++;
        }
        return result;
    }

    /** Axis-aligned source extent required for a square rotated by the supplied angle. */
    public static double rotatedSquareExtentFactor(double clockwiseDegrees) {
        requireFinite(clockwiseDegrees, "clockwiseDegrees");
        double radians = Math.toRadians(clockwiseDegrees);
        return Math.abs(Math.cos(radians)) + Math.abs(Math.sin(radians));
    }

    /** Rotates a screen-space offset clockwise; positive Y points down. */
    public static Point rotateScreenOffset(double x, double y, double clockwiseDegrees) {
        requireFinite(x, "x");
        requireFinite(y, "y");
        requireFinite(clockwiseDegrees, "clockwiseDegrees");
        double radians = Math.toRadians(clockwiseDegrees);
        double cosine = Math.cos(radians);
        double sine = Math.sin(radians);
        return new Point(
                cosine * x - sine * y,
                sine * x + cosine * y
        );
    }

    private static double normalizeDegrees(double degrees) {
        double normalized = degrees % FULL_TURN_DEGREES;
        return normalized < 0.0D ? normalized + FULL_TURN_DEGREES : normalized;
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireFinitePositive(double value, String name) {
        requireFinite(value, name);
        if (value <= 0.0D) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireZoomRange(double minimum, double maximum) {
        requireFinitePositive(minimum, "minimumBlocksPerPixel");
        requireFinitePositive(maximum, "maximumBlocksPerPixel");
        if (maximum <= minimum) {
            throw new IllegalArgumentException("maximumBlocksPerPixel must be greater than minimumBlocksPerPixel");
        }
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    public record Point(double x, double y) {
    }
}
