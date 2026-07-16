package com.zoyluo.minecraftmap.client.render;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.RotationAxis;

/**
 * Draws the bounded, allocation-free pixel glyphs used by minimap waypoints.
 *
 * <p>Every regular glyph fits in a 7 x 7 logical-pixel box. Unknown stable IDs deliberately
 * fall back to the marker pin, so data from a newer version or another integration remains
 * visible instead of disappearing.</p>
 */
public final class WaypointMarkerRenderer {
    public static final String MARKER_ICON_ID = "minecraft_map:marker";
    public static final String DEATH_ICON_ID = "minecraft_map:death";

    private static final int GLYPH_SIZE = 7;
    private static final int GLYPH_HALF_EXTENT = GLYPH_SIZE / 2;
    private static final int EDGE_INSET = 5;
    private static final int OUTLINE = 0xE612151B;

    private static final int EDGE_OUTLINE_TOP = -3;
    private static final int[] EDGE_OUTLINE_HALF_WIDTHS = {0, 1, 2, 3};
    private static final int EDGE_FILL_TOP = -2;
    private static final int[] EDGE_FILL_HALF_WIDTHS = {0, 1, 2};

    private WaypointMarkerRenderer() {
    }

    /** Draws one regular waypoint icon centered at the supplied logical screen pixel. */
    public static void draw(
            DrawContext context,
            int centerX,
            int centerY,
            String iconId,
            int argb,
            boolean deathPoint
    ) {
        Glyph glyph = glyph(iconId, deathPoint);
        drawMask(context, centerX, centerY, glyph.outlineRows, OUTLINE);
        drawMask(context, centerX, centerY, glyph.fillRows, argb);
    }

    /**
     * Draws a compact triangle whose tip faces the off-map target. The projection is computed
     * separately so circular and square minimaps share exactly the same clipping contract.
     */
    public static void drawEdgeIndicator(
            DrawContext context,
            EdgeProjection projection,
            int argb
    ) {
        context.getMatrices().push();
        context.getMatrices().translate(projection.centerX, projection.centerY, 0.0F);
        if (projection.clockwiseDegrees != 0.0D) {
            context.getMatrices().multiply(RotationAxis.POSITIVE_Z.rotationDegrees(
                    (float) projection.clockwiseDegrees
            ));
        }
        drawTriangleRows(context, OUTLINE, EDGE_OUTLINE_HALF_WIDTHS, EDGE_OUTLINE_TOP);
        drawTriangleRows(context, argb, EDGE_FILL_HALF_WIDTHS, EDGE_FILL_TOP);
        context.getMatrices().pop();
    }

    /**
     * Projects a target direction onto the safe inner boundary of a square or circular minimap.
     * The returned unit vector always retains the original target direction.
     */
    static EdgeProjection projectToEdge(
            int left,
            int top,
            int size,
            boolean circle,
            double directionX,
            double directionY
    ) {
        if (size < EDGE_INSET * 2 + 1) {
            throw new IllegalArgumentException("size is too small for an edge indicator");
        }
        if (!Double.isFinite(directionX) || !Double.isFinite(directionY)) {
            throw new IllegalArgumentException("edge direction must be finite");
        }
        double magnitude = Math.hypot(directionX, directionY);
        if (magnitude == 0.0D) {
            throw new IllegalArgumentException("edge direction cannot be zero");
        }
        double unitX = directionX / magnitude;
        double unitY = directionY / magnitude;
        double safeExtent = size * 0.5D - EDGE_INSET;
        double distance = circle
                ? safeExtent
                : safeExtent / Math.max(Math.abs(unitX), Math.abs(unitY));
        int mapCenterX = left + size / 2;
        int mapCenterY = top + size / 2;
        return new EdgeProjection(
                mapCenterX + (int) Math.round(unitX * distance),
                mapCenterY + (int) Math.round(unitY * distance),
                unitX,
                unitY,
                normalizeDegrees(Math.toDegrees(Math.atan2(unitX, -unitY)))
        );
    }

    static int iconHalfExtent() {
        return GLYPH_HALF_EXTENT;
    }

    static GlyphKind resolvedKind(String iconId, boolean deathPoint) {
        return glyph(iconId, deathPoint).kind;
    }

    static GlyphBounds glyphBounds(String iconId, boolean deathPoint) {
        Glyph glyph = glyph(iconId, deathPoint);
        int minimumX = GLYPH_HALF_EXTENT;
        int minimumY = GLYPH_HALF_EXTENT;
        int maximumX = -GLYPH_HALF_EXTENT;
        int maximumY = -GLYPH_HALF_EXTENT;
        for (int row = 0; row < GLYPH_SIZE; row++) {
            int mask = glyph.outlineRows[row] | glyph.fillRows[row];
            for (int column = 0; column < GLYPH_SIZE; column++) {
                if ((mask & bit(column)) == 0) {
                    continue;
                }
                int x = column - GLYPH_HALF_EXTENT;
                int y = row - GLYPH_HALF_EXTENT;
                minimumX = Math.min(minimumX, x);
                minimumY = Math.min(minimumY, y);
                maximumX = Math.max(maximumX, x);
                maximumY = Math.max(maximumY, y);
            }
        }
        return new GlyphBounds(minimumX, minimumY, maximumX, maximumY);
    }

    static long glyphSignature(String iconId, boolean deathPoint) {
        Glyph glyph = glyph(iconId, deathPoint);
        long signature = 17L;
        for (int row = 0; row < GLYPH_SIZE; row++) {
            signature = signature * 131L + glyph.outlineRows[row];
            signature = signature * 131L + glyph.fillRows[row];
        }
        return signature;
    }

    private static Glyph glyph(String iconId, boolean deathPoint) {
        if (deathPoint) {
            return Glyph.DEATH;
        }
        String normalized = iconId == null ? "" : iconId;
        return switch (normalized) {
            case MARKER_ICON_ID -> Glyph.MARKER;
            case "minecraft_map:home" -> Glyph.HOME;
            case "minecraft_map:portal" -> Glyph.PORTAL;
            case "minecraft_map:chest" -> Glyph.CHEST;
            case "minecraft_map:danger" -> Glyph.DANGER;
            case DEATH_ICON_ID -> Glyph.DEATH;
            default -> Glyph.MARKER;
        };
    }

    private static void drawMask(
            DrawContext context,
            int centerX,
            int centerY,
            int[] rows,
            int color
    ) {
        for (int row = 0; row < GLYPH_SIZE; row++) {
            int mask = rows[row];
            int column = 0;
            while (column < GLYPH_SIZE) {
                while (column < GLYPH_SIZE && (mask & bit(column)) == 0) {
                    column++;
                }
                int start = column;
                while (column < GLYPH_SIZE && (mask & bit(column)) != 0) {
                    column++;
                }
                if (start < column) {
                    int y = centerY + row - GLYPH_HALF_EXTENT;
                    context.fill(
                            centerX + start - GLYPH_HALF_EXTENT,
                            y,
                            centerX + column - GLYPH_HALF_EXTENT,
                            y + 1,
                            color
                    );
                }
            }
        }
    }

    private static int bit(int column) {
        return 1 << (GLYPH_SIZE - 1 - column);
    }

    private static void drawTriangleRows(
            DrawContext context,
            int color,
            int[] halfWidths,
            int top
    ) {
        for (int row = 0; row < halfWidths.length; row++) {
            int halfWidth = halfWidths[row];
            int y = top + row;
            context.fill(-halfWidth, y, halfWidth + 1, y + 1, color);
        }
    }

    private static double normalizeDegrees(double value) {
        double normalized = value % 360.0D;
        return normalized < 0.0D ? normalized + 360.0D : normalized;
    }

    enum GlyphKind {
        MARKER,
        HOME,
        PORTAL,
        CHEST,
        DANGER,
        DEATH
    }

    record GlyphBounds(int minimumX, int minimumY, int maximumX, int maximumY) {
    }

    record EdgeProjection(
            int centerX,
            int centerY,
            double directionX,
            double directionY,
            double clockwiseDegrees
    ) {
    }

    private enum Glyph {
        MARKER(GlyphKind.MARKER,
                rows("0011100", "0111110", "1111111", "1111111", "0111110", "0011100", "0001000"),
                rows("0000000", "0011100", "0100010", "0100010", "0011100", "0001000", "0001000")),
        HOME(GlyphKind.HOME,
                rows("0001000", "0011100", "0111110", "1111111", "0111110", "0111110", "0111110"),
                rows("0000000", "0001000", "0011100", "0111110", "0011100", "0010100", "0010100")),
        PORTAL(GlyphKind.PORTAL,
                rows("0111110", "1111111", "1100011", "1100011", "1100011", "1111111", "0111110"),
                rows("0011100", "0111110", "0100010", "0100010", "0100010", "0111110", "0011100")),
        CHEST(GlyphKind.CHEST,
                rows("0000000", "0111110", "1111111", "1111111", "1111111", "1111111", "0111110"),
                rows("0000000", "0011100", "0111110", "0101010", "0110110", "0111110", "0011100")),
        DANGER(GlyphKind.DANGER,
                rows("0001000", "0011100", "0011100", "0111110", "0111110", "1111111", "1111111"),
                rows("0000000", "0001000", "0001000", "0010100", "0010100", "0110110", "0011100")),
        DEATH(GlyphKind.DEATH,
                rows("0111110", "1111111", "1111111", "1111111", "0111110", "0011100", "0110110"),
                rows("0011100", "0101010", "0110110", "0111110", "0011100", "0001000", "0100010"));

        private final GlyphKind kind;
        private final int[] outlineRows;
        private final int[] fillRows;

        Glyph(GlyphKind kind, int[] outlineRows, int[] fillRows) {
            this.kind = kind;
            this.outlineRows = outlineRows;
            this.fillRows = fillRows;
        }

        private static int[] rows(String... values) {
            if (values.length != GLYPH_SIZE) {
                throw new IllegalArgumentException("glyph must contain exactly seven rows");
            }
            int[] result = new int[GLYPH_SIZE];
            for (int index = 0; index < values.length; index++) {
                result[index] = Integer.parseInt(values[index], 2);
            }
            return result;
        }
    }
}
