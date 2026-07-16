package com.zoyluo.minecraftmap.client.render;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexRendering;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Objects;

public final class WaypointWorldRenderer {
    private static final double MAXIMUM_DISTANCE_SQUARED = 512.0 * 512.0;
    private static final int MAXIMUM_RENDERED_MARKERS = 128;

    private final WorldWaypointProvider provider;

    public WaypointWorldRenderer(WorldWaypointProvider provider) {
        this.provider = Objects.requireNonNull(provider, "provider");
    }

    public void render(WorldRenderContext context) {
        if (!provider.worldWaypointsEnabled()) {
            return;
        }
        MatrixStack matrices = context.matrixStack();
        VertexConsumerProvider consumers = context.consumers();
        if (matrices == null || consumers == null) {
            return;
        }
        List<WorldWaypointMarker> markers = provider.visibleWorldMarkers();
        if (markers.isEmpty()) {
            return;
        }
        Vec3d camera = context.camera().getPos();
        VertexConsumer consumer = consumers.getBuffer(RenderLayer.getDebugFilledBox());
        double bottom = context.world().getBottomY();
        double top = context.world().getTopYInclusive() + 1.0;
        int rendered = 0;
        for (WorldWaypointMarker marker : markers) {
            if (rendered >= MAXIMUM_RENDERED_MARKERS) {
                break;
            }
            double dx = marker.x() - camera.x;
            double dy = marker.y() - camera.y;
            double dz = marker.z() - camera.z;
            if (dx * dx + dy * dy + dz * dz > MAXIMUM_DISTANCE_SQUARED) {
                continue;
            }
            rendered++;
            float red = ((marker.argb() >> 16) & 0xFF) / 255.0F;
            float green = ((marker.argb() >> 8) & 0xFF) / 255.0F;
            float blue = (marker.argb() & 0xFF) / 255.0F;
            VertexRendering.drawFilledBox(
                    matrices,
                    consumer,
                    marker.x() - 0.08 - camera.x,
                    bottom - camera.y,
                    marker.z() - 0.08 - camera.z,
                    marker.x() + 0.08 - camera.x,
                    top - camera.y,
                    marker.z() + 0.08 - camera.z,
                    red,
                    green,
                    blue,
                    marker.deathPoint() ? 0.42F : 0.28F
            );
            VertexRendering.drawFilledBox(
                    matrices,
                    consumer,
                    marker.x() - 0.35 - camera.x,
                    marker.y() - 0.35 - camera.y,
                    marker.z() - 0.35 - camera.z,
                    marker.x() + 0.35 - camera.x,
                    marker.y() + 0.35 - camera.y,
                    marker.z() + 0.35 - camera.z,
                    red,
                    green,
                    blue,
                    0.85F
            );
        }
    }
}
