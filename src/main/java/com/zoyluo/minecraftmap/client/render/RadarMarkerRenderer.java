package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.radar.RadarCategory;
import com.zoyluo.minecraftmap.radar.RadarPoint;
import net.minecraft.client.gui.DrawContext;

import java.util.Objects;

/** Draws one consistent radar glyph vocabulary across the HUD, world map, and settings preview. */
public final class RadarMarkerRenderer {
    private RadarMarkerRenderer() {
    }

    public static void draw(
            DrawContext context,
            int centerX,
            int centerY,
            RadarPoint point,
            double mapRotationDegrees,
            int dotOutlineColor
    ) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(point, "point");
        if (glyphKind(point.category()) == GlyphKind.PLAYER_TRIANGLE) {
            PlayerMarkerRenderer.draw(
                    context,
                    centerX,
                    centerY,
                    playerRotationDegrees(point.yaw(), mapRotationDegrees),
                    point.category().argb()
            );
            return;
        }
        context.fill(centerX - 2, centerY - 2, centerX + 3, centerY + 3, dotOutlineColor);
        context.fill(centerX - 1, centerY - 1, centerX + 2, centerY + 2, point.category().argb());
    }

    static GlyphKind glyphKind(RadarCategory category) {
        Objects.requireNonNull(category, "category");
        return category == RadarCategory.SELF || category == RadarCategory.PLAYER
                ? GlyphKind.PLAYER_TRIANGLE
                : GlyphKind.ENTITY_DOT;
    }

    static double playerRotationDegrees(float entityYawDegrees, double mapRotationDegrees) {
        double safeEntityYaw = Float.isFinite(entityYawDegrees) ? entityYawDegrees : 0.0D;
        double safeMapRotation = Double.isFinite(mapRotationDegrees) ? mapRotationDegrees : 0.0D;
        return MapRenderMath.mapAlignedArrowRotationDegrees(safeEntityYaw, safeMapRotation);
    }

    enum GlyphKind {
        PLAYER_TRIANGLE,
        ENTITY_DOT
    }
}
