package com.zoyluo.minecraftmap.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.zoyluo.minecraftmap.radar.RadarCategory;
import com.zoyluo.minecraftmap.radar.RadarPoint;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.text.Text;
import net.minecraft.util.math.RotationAxis;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class MapHudRenderer implements AutoCloseable {
    private static final int TEXTURE_SIZE = 128;
    private static final float DETAIL_TEXT_SCALE = 0.5F;
    private static final int DETAIL_MAP_GAP = 2;
    private static final int DETAIL_LINE_GAP = 1;
    private static final int DETAIL_SCREEN_INSET = 2;

    private final MinecraftClient client;
    private final HudViewProvider provider;
    private MapTextureCanvas canvas;
    private ViewKey lastView;
    private long lastBuildTick = Long.MIN_VALUE;

    public MapHudRenderer(MinecraftClient client, HudViewProvider provider) {
        this.client = Objects.requireNonNull(client, "client");
        this.provider = Objects.requireNonNull(provider, "provider");
    }

    public void render(DrawContext context, RenderTickCounter tickCounter) {
        if (!MinecraftClient.isHudEnabled()) {
            return;
        }
        if (!provider.hudEnabled()) {
            return;
        }
        HudMapState state = provider.hudState().orElse(null);
        if (state == null || !state.enabled()) {
            return;
        }
        int margin = Math.max(0, Math.min(64, state.margin()));
        int requestedSize = Math.max(48, Math.min(512, state.size()));
        int screenWidth = context.getScaledWindowWidth();
        int screenHeight = context.getScaledWindowHeight();
        List<Text> detailLines = detailLines(state);
        int detailReserve = detailLabelReservedHeight(detailLines.size(), client.textRenderer.fontHeight);
        int bottomInset = detailLabelBottomInset(margin, detailLines.size());
        int availableSize = Math.max(48, Math.min(
                screenWidth - margin * 2,
                screenHeight - margin - bottomInset - detailReserve
        ));
        int size = Math.min(requestedSize, availableSize);
        int x = switch (state.position()) {
            case TOP_LEFT, BOTTOM_LEFT -> margin;
            case TOP_RIGHT, BOTTOM_RIGHT -> screenWidth - margin - size;
            case TOP_CENTER, BOTTOM_CENTER -> (screenWidth - size) / 2;
        };
        int y = switch (state.position()) {
            case TOP_LEFT, TOP_RIGHT, TOP_CENTER -> margin;
            case BOTTOM_LEFT, BOTTOM_RIGHT, BOTTOM_CENTER -> screenHeight - bottomInset - size - detailReserve;
        };
        if (!state.ready()) {
            drawFrame(context, x, y, size, state.shape(), state.border());
            context.drawCenteredTextWithShadow(
                    client.textRenderer,
                    Text.translatable("hud.minecraft_map.loading"),
                    x + size / 2,
                    y + size / 2 - 4,
                    0xFFC8CED8
            );
            return;
        }

        ensureCanvas();
        int sampleSize = state.rotateWithPlayer() && state.shape() == HudMapState.Shape.SQUARE
                ? MapRenderMath.squareOverscanPixels(size)
                : size;
        int sampleLeft = x - (sampleSize - size) / 2;
        int sampleTop = y - (sampleSize - size) / 2;
        double mapRotation = state.rotateWithPlayer()
                ? MapRenderMath.playerUpMapRotationDegrees(state.playerYaw())
                : 0.0D;
        double textureBlocksPerPixel = clampZoom(state.blocksPerLogicalPixel()) * sampleSize / TEXTURE_SIZE;
        long tick = client.world == null ? 0L : client.world.getTime();
        ViewKey current = new ViewKey(
                state.profileId(), state.dimensionId(), state.layer().storageName(),
                (int) Math.floor(state.playerX()), (int) Math.floor(state.playerZ()),
                textureBlocksPerPixel, sampleSize, state.shape(), state.contentRevision()
        );
        if (!current.equals(lastView) || tick - lastBuildTick >= 20L) {
            canvas.rebuild(
                    provider,
                    state.profileId(),
                    state.dimensionId(),
                    state.layer(),
                    state.playerX(),
                    state.playerZ(),
                    textureBlocksPerPixel,
                    state.shape() == HudMapState.Shape.CIRCLE,
                    state.border()
            );
            lastView = current;
            lastBuildTick = tick;
        }

        drawFrame(context, x, y, size, state.shape(), state.border());
        context.enableScissor(x, y, x + size, y + size);
        context.getMatrices().push();
        if (state.rotateWithPlayer()) {
            context.getMatrices().translate(x + size / 2.0F, y + size / 2.0F, 0.0F);
            context.getMatrices().multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) mapRotation));
            context.getMatrices().translate(-(x + size / 2.0F), -(y + size / 2.0F), 0.0F);
        }
        canvas.draw(context, sampleLeft, sampleTop, sampleSize, sampleSize, state.opacity());
        if (state.showChunkBoundaries()) {
            drawChunkBoundaries(context, state, sampleLeft, sampleTop, sampleSize);
        }
        context.getMatrices().pop();
        drawMarkers(context, state, x, y, size, mapRotation);
        drawRadar(context, state, x, y, size, mapRotation);
        context.disableScissor();
        drawSelfMarker(context, state, x + size / 2, y + size / 2);
        if (state.showCardinals()) {
            drawNorthIndicator(context, state, x, y, size, mapRotation);
        }
        if (!detailLines.isEmpty()) {
            List<Integer> detailWidths = detailLines.stream()
                    .map(client.textRenderer::getWidth)
                    .toList();
            HudDetailLayout detailLayout = hudDetailLayout(
                    x,
                    y,
                    size,
                    detailWidths,
                    client.textRenderer.fontHeight,
                    screenWidth,
                    screenHeight
            );
            drawSmallDetailLabels(context, detailLines, detailLayout);
        }
    }

    private static List<Text> detailLines(HudMapState state) {
        List<Text> lines = new ArrayList<>(visibleDetailLineCount(
                state.showCoordinates(),
                state.showBiome(),
                state.showHeight(),
                state.privacyMode()
        ));
        if (state.showCoordinates()) {
            lines.add(state.privacyMode()
                    ? Text.translatable("hud.minecraft_map.coordinates.hidden")
                    : Text.translatable(
                            "hud.minecraft_map.coordinates",
                            (int) Math.floor(state.playerX()),
                            (int) Math.floor(state.playerY()),
                            (int) Math.floor(state.playerZ())
                    ));
        }
        if (!state.privacyMode() && state.showBiome()) {
            lines.add(Text.translatable("hud.minecraft_map.biome", state.biomeId()));
        }
        if (!state.privacyMode() && state.showHeight()) {
            lines.add(Text.translatable("hud.minecraft_map.height", (int) Math.floor(state.playerY())));
        }
        return List.copyOf(lines);
    }

    private void drawMarkers(
            DrawContext context,
            HudMapState state,
            int x,
            int y,
            int size,
            double mapRotation
    ) {
        double pixelsPerBlock = 1.0 / clampZoom(state.blocksPerLogicalPixel());
        int distanceLabels = 0;
        int centerX = x + size / 2;
        int centerY = y + size / 2;
        int markerInset = WaypointMarkerRenderer.iconHalfExtent() + 1;
        double maximumCircleRadius = size * 0.5D - WaypointMarkerRenderer.iconHalfExtent() - 2.0D;
        for (HudMarker marker : state.markers()) {
            MapRenderMath.Point offset = projectedOffset(
                    state,
                    (marker.x() - state.playerX()) * pixelsPerBlock,
                    (marker.z() - state.playerZ()) * pixelsPerBlock,
                    mapRotation
            );
            int markerX = centerX + (int) Math.round(offset.x());
            int markerY = centerY + (int) Math.round(offset.y());
            double radialX = markerX - centerX;
            double radialY = markerY - centerY;
            boolean circleEdge = state.shape() == HudMapState.Shape.CIRCLE
                    && radialX * radialX + radialY * radialY
                    > maximumCircleRadius * maximumCircleRadius;
            boolean edge = circleEdge || markerX < x + markerInset || markerX >= x + size - markerInset
                    || markerY < y + markerInset || markerY >= y + size - markerInset;
            if (edge) {
                WaypointMarkerRenderer.drawEdgeIndicator(
                        context,
                        WaypointMarkerRenderer.projectToEdge(
                                x,
                                y,
                                size,
                                state.shape() == HudMapState.Shape.CIRCLE,
                                offset.x(),
                                offset.y()
                        ),
                        marker.argb()
                );
                continue;
            }
            WaypointMarkerRenderer.draw(
                    context,
                    markerX,
                    markerY,
                    marker.iconId(),
                    marker.argb(),
                    marker.deathPoint()
            );
            if (state.showWaypointDistance() && distanceLabels < 8) {
                int distance = (int) Math.round(Math.hypot(
                        marker.x() - state.playerX(),
                        marker.z() - state.playerZ()
                ));
                context.drawCenteredTextWithShadow(
                        client.textRenderer,
                        Text.translatable("hud.minecraft_map.waypoint_distance", distance),
                        markerX,
                        markerY + WaypointMarkerRenderer.iconHalfExtent() + 3,
                        0xFFFFFFFF
                );
                distanceLabels++;
            }
        }
    }

    private void drawRadar(
            DrawContext context,
            HudMapState state,
            int x,
            int y,
            int size,
            double mapRotation
    ) {
        double pixelsPerBlock = 1.0 / clampZoom(state.blocksPerLogicalPixel());
        for (RadarPoint point : state.radar()) {
            if (point.category() == RadarCategory.SELF) {
                continue;
            }
            MapRenderMath.Point offset = projectedOffset(
                    state,
                    (point.x() - state.playerX()) * pixelsPerBlock,
                    (point.z() - state.playerZ()) * pixelsPerBlock,
                    mapRotation
            );
            int pointX = x + size / 2 + (int) Math.round(offset.x());
            int pointY = y + size / 2 + (int) Math.round(offset.y());
            if (pointX < x || pointX >= x + size || pointY < y || pointY >= y + size) {
                continue;
            }
            if (state.shape() == HudMapState.Shape.CIRCLE) {
                double dx = pointX + 0.5D - (x + size * 0.5D);
                double dy = pointY + 0.5D - (y + size * 0.5D);
                double radius = size * 0.5D - 3.0D;
                if (dx * dx + dy * dy > radius * radius) {
                    continue;
                }
            }
            RadarMarkerRenderer.draw(context, pointX, pointY, point, mapRotation, 0xB0000000);
        }
    }

    private static void drawChunkBoundaries(
            DrawContext context,
            HudMapState state,
            int x,
            int y,
            int size
    ) {
        double blocksPerPixel = clampZoom(state.blocksPerLogicalPixel());
        double minimumX = state.playerX() - size * 0.5D * blocksPerPixel;
        double maximumX = state.playerX() + size * 0.5D * blocksPerPixel;
        double minimumZ = state.playerZ() - size * 0.5D * blocksPerPixel;
        double maximumZ = state.playerZ() + size * 0.5D * blocksPerPixel;
        int maximumLines = Math.min(256, (int) Math.ceil(size * blocksPerPixel / 16.0D) + 2);
        int drawnX = 0;
        int firstX = Math.floorDiv((int) Math.floor(minimumX), 16) * 16;
        for (int boundary = firstX; boundary <= maximumX && drawnX < maximumLines;
             boundary += 16, drawnX++) {
            int screenX = x + size / 2 + (int) Math.round((boundary - state.playerX()) / blocksPerPixel);
            if (screenX >= x && screenX < x + size) {
                int lineTop = y;
                int lineBottom = y + size;
                if (state.shape() == HudMapState.Shape.CIRCLE) {
                    double dx = screenX + 0.5D - (x + size * 0.5D);
                    double radius = size * 0.5D;
                    double halfHeight = Math.sqrt(Math.max(0.0D, radius * radius - dx * dx));
                    lineTop = (int) Math.ceil(y + radius - halfHeight);
                    lineBottom = (int) Math.floor(y + radius + halfHeight);
                }
                context.fill(screenX, lineTop, screenX + 1, lineBottom, 0x4598A6B8);
            }
        }
        int drawnZ = 0;
        int firstZ = Math.floorDiv((int) Math.floor(minimumZ), 16) * 16;
        for (int boundary = firstZ; boundary <= maximumZ && drawnZ < maximumLines;
             boundary += 16, drawnZ++) {
            int screenY = y + size / 2 + (int) Math.round((boundary - state.playerZ()) / blocksPerPixel);
            if (screenY >= y && screenY < y + size) {
                int lineLeft = x;
                int lineRight = x + size;
                if (state.shape() == HudMapState.Shape.CIRCLE) {
                    double dy = screenY + 0.5D - (y + size * 0.5D);
                    double radius = size * 0.5D;
                    double halfWidth = Math.sqrt(Math.max(0.0D, radius * radius - dy * dy));
                    lineLeft = (int) Math.ceil(x + radius - halfWidth);
                    lineRight = (int) Math.floor(x + radius + halfWidth);
                }
                context.fill(lineLeft, screenY, lineRight, screenY + 1, 0x4598A6B8);
            }
        }
    }

    private static void drawSelfMarker(DrawContext context, HudMapState state, int centerX, int centerY) {
        double mapRotation = state.rotateWithPlayer()
                ? MapRenderMath.playerUpMapRotationDegrees(state.playerYaw())
                : 0.0D;
        double rotation = MapRenderMath.mapAlignedArrowRotationDegrees(state.playerYaw(), mapRotation);
        PlayerMarkerRenderer.draw(context, centerX, centerY, rotation);
    }

    private void drawNorthIndicator(
            DrawContext context,
            HudMapState state,
            int x,
            int y,
            int size,
            double mapRotation
    ) {
        MapRenderMath.Point direction = state.rotateWithPlayer()
                ? MapRenderMath.rotateScreenOffset(0.0D, -1.0D, mapRotation)
                : new MapRenderMath.Point(0.0D, -1.0D);
        double insetExtent = Math.max(1.0D, size * 0.5D - 8.0D);
        double distance = state.shape() == HudMapState.Shape.SQUARE
                ? insetExtent / Math.max(Math.abs(direction.x()), Math.abs(direction.y()))
                : insetExtent;
        int northX = (int) Math.round(x + size * 0.5D + direction.x() * distance);
        int northY = (int) Math.round(
                y + size * 0.5D + direction.y() * distance - client.textRenderer.fontHeight * 0.5D
        );
        context.drawCenteredTextWithShadow(
                client.textRenderer,
                Text.translatable("hud.minecraft_map.north"),
                northX,
                northY,
                0xFFFFFFFF
        );
    }

    private static MapRenderMath.Point projectedOffset(
            HudMapState state,
            double x,
            double y,
            double mapRotation
    ) {
        return state.rotateWithPlayer()
                ? MapRenderMath.rotateScreenOffset(x, y, mapRotation)
                : new MapRenderMath.Point(x, y);
    }

    static int visibleDetailLineCount(
            boolean showCoordinates,
            boolean showBiome,
            boolean showHeight,
            boolean privacyMode
    ) {
        int lines = showCoordinates ? 1 : 0;
        if (!privacyMode) {
            lines += showBiome ? 1 : 0;
            lines += showHeight ? 1 : 0;
        }
        return lines;
    }

    static HudDetailLayout hudDetailLayout(
            int mapLeft,
            int mapTop,
            int mapSize,
            List<Integer> textWidths,
            int fontHeight,
            int screenWidth,
            int screenHeight
    ) {
        Objects.requireNonNull(textWidths, "textWidths");
        int lineCount = textWidths.size();
        int maximumTextWidth = textWidths.stream()
                .mapToInt(width -> Math.max(0, Objects.requireNonNull(width, "textWidth")))
                .max()
                .orElse(0);
        int scaledTextWidth = (int) Math.ceil(maximumTextWidth * DETAIL_TEXT_SCALE);
        int lineHeight = detailLabelLineHeight(fontHeight);
        int stackHeight = detailLabelStackHeight(lineCount, fontHeight);
        int halfTextWidth = (int) Math.ceil(scaledTextWidth * 0.5D);
        int minimumCenterX = DETAIL_SCREEN_INSET + halfTextWidth;
        int maximumCenterX = Math.max(
                minimumCenterX,
                screenWidth - DETAIL_SCREEN_INSET - halfTextWidth
        );
        int centerX = clamp(mapLeft + mapSize / 2, minimumCenterX, maximumCenterX);
        int requestedTop = mapTop + mapSize + (lineCount == 0 ? 0 : DETAIL_MAP_GAP);
        int maximumTop = Math.max(
                DETAIL_SCREEN_INSET,
                screenHeight - DETAIL_SCREEN_INSET - stackHeight
        );
        return new HudDetailLayout(
                centerX,
                clamp(requestedTop, DETAIL_SCREEN_INSET, maximumTop),
                lineHeight,
                DETAIL_LINE_GAP,
                lineCount
        );
    }

    static int detailLabelReservedHeight(int lineCount, int fontHeight) {
        return lineCount <= 0 ? 0 : DETAIL_MAP_GAP + detailLabelStackHeight(lineCount, fontHeight);
    }

    static int detailLabelBottomInset(int margin, int lineCount) {
        int safeMargin = Math.max(0, margin);
        return lineCount <= 0 ? safeMargin : Math.max(safeMargin, DETAIL_SCREEN_INSET);
    }

    private static int detailLabelLineHeight(int fontHeight) {
        return (int) Math.ceil(Math.max(1, fontHeight) * DETAIL_TEXT_SCALE);
    }

    private static int detailLabelStackHeight(int lineCount, int fontHeight) {
        if (lineCount <= 0) {
            return 0;
        }
        return lineCount * detailLabelLineHeight(fontHeight) + (lineCount - 1) * DETAIL_LINE_GAP;
    }

    private void drawSmallDetailLabels(DrawContext context, List<Text> lines, HudDetailLayout layout) {
        for (int index = 0; index < lines.size(); index++) {
            Text line = lines.get(index);
            int width = client.textRenderer.getWidth(line);
            context.getMatrices().push();
            context.getMatrices().translate(layout.centerX(), layout.lineTop(index), 0.0F);
            context.getMatrices().scale(DETAIL_TEXT_SCALE, DETAIL_TEXT_SCALE, 1.0F);
            context.drawTextWithShadow(client.textRenderer, line, -width / 2, 0, 0xFFFFFFFF);
            context.getMatrices().pop();
        }
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static void drawFrame(
            DrawContext context,
            int x,
            int y,
            int size,
            HudMapState.Shape shape,
            boolean border
    ) {
        if (shape == HudMapState.Shape.CIRCLE) {
            return;
        }
        context.fill(x - 2, y - 2, x + size + 2, y + size + 2, 0xD810141B);
        if (border) {
            context.drawBorder(x - 1, y - 1, size + 2, size + 2, 0xFF708090);
        }
    }

    private void ensureCanvas() {
        if (canvas == null) {
            RenderSystem.assertOnRenderThread();
            canvas = new MapTextureCanvas(client, TEXTURE_SIZE, TEXTURE_SIZE, "minecraft_map_minimap");
        }
    }

    private static double clampZoom(double zoom) {
        return Math.max(1.0 / 16.0, Math.min(4.0, zoom));
    }

    @Override
    public void close() {
        if (canvas != null) {
            canvas.close();
            canvas = null;
        }
        // A resource reload can recreate the texture during the same world tick. Force the new
        // canvas to rebuild even when the logical view key itself did not change.
        lastView = null;
        lastBuildTick = Long.MIN_VALUE;
    }

    private record ViewKey(
            String profile,
            String dimension,
            String layer,
            int blockX,
            int blockZ,
            double zoom,
            int sampleSize,
            HudMapState.Shape shape,
            long revision
    ) {
    }

    record HudDetailLayout(int centerX, int firstTop, int lineHeight, int lineGap, int lineCount) {
        HudDetailLayout {
            if (lineHeight <= 0 || lineGap < 0 || lineCount < 0) {
                throw new IllegalArgumentException("HUD detail layout values are invalid");
            }
        }

        int lineTop(int index) {
            if (index < 0 || index >= lineCount) {
                throw new IndexOutOfBoundsException(index);
            }
            return firstTop + index * (lineHeight + lineGap);
        }
    }
}
