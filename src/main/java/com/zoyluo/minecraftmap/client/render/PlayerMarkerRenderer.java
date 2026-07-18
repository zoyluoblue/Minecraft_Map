package com.zoyluo.minecraftmap.client.render;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.RotationAxis;

/** Draws the shared, compact player-heading glyph used by every map surface. */
public final class PlayerMarkerRenderer {
    private static final int OUTLINE = 0xE612151B;
    private static final int FILL = 0xFFFFFFFF;

    private PlayerMarkerRenderer() {
    }

    /**
     * Draws a wide, low-profile triangle whose tip initially faces screen-up, then rotates it
     * clockwise around the supplied center. The one-pixel dark rim keeps the white marker legible
     * over snow, water, and unexplored terrain without introducing a texture allocation.
     */
    public static void draw(DrawContext context, int centerX, int centerY, double clockwiseDegrees) {
        draw(context, centerX, centerY, clockwiseDegrees, FILL);
    }

    /** Draws the shared player triangle with a surface-specific player color. */
    public static void draw(
            DrawContext context,
            int centerX,
            int centerY,
            double clockwiseDegrees,
            int fillColor
    ) {
        context.getMatrices().push();
        context.getMatrices().translate(centerX, centerY, 0.0F);
        if (clockwiseDegrees != 0.0D) {
            context.getMatrices().multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) clockwiseDegrees));
        }

        drawTriangleRows(context, OUTLINE, OUTLINE_HALF_WIDTHS, OUTLINE_TOP);
        drawTriangleRows(context, fillColor, FILL_HALF_WIDTHS, FILL_TOP);
        context.getMatrices().pop();
    }

    private static void drawTriangleRows(DrawContext context, int color, int[] halfWidths, int top) {
        for (int row = 0; row < halfWidths.length; row++) {
            int halfWidth = halfWidths[row];
            int y = top + row;
            context.fill(-halfWidth, y, halfWidth + 1, y + 1, color);
        }
    }

    // Rounded to whole logical pixels, this 5 x 3 silhouette is approximately one third of the
    // former 13 x 8 marker. The 3 x 2 inset preserves a visible white heading while the dark side
    // pixels keep it legible over bright terrain.
    private static final int OUTLINE_TOP = -2;
    private static final int[] OUTLINE_HALF_WIDTHS = {0, 1, 2};
    private static final int FILL_TOP = -1;
    private static final int[] FILL_HALF_WIDTHS = {0, 1};

    static int outlineWidth() {
        int baseHalfWidth = OUTLINE_HALF_WIDTHS[OUTLINE_HALF_WIDTHS.length - 1];
        return baseHalfWidth * 2 + 1;
    }

    static int outlineHeight() {
        return OUTLINE_HALF_WIDTHS.length;
    }
}
