package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.lod.LodLevel;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Render-thread-owned bounded texture assembled only from active or asynchronously requested tiles. */
public final class MapTextureCanvas implements AutoCloseable {
    private static final int MAXIMUM_REQUESTS_PER_BUILD = 64;
    private static final int MAXIMUM_CONSIDERED_TILES_PER_BUILD = 65 * 65;
    private final MinecraftClient client;
    private final int textureWidth;
    private final int textureHeight;
    private final NativeImageBackedTexture texture;
    private final Identifier textureId;
    private final AsyncLodCache lodCache;
    private final int[] rasterArgb;
    private final byte[] rasterStates;
    private boolean closed;

    public MapTextureCanvas(MinecraftClient client, int textureWidth, int textureHeight, String debugName) {
        this.client = Objects.requireNonNull(client, "client");
        if (textureWidth < 16 || textureWidth > 512 || textureHeight < 16 || textureHeight > 512) {
            throw new IllegalArgumentException("Map texture dimensions must be within 16..512");
        }
        this.textureWidth = textureWidth;
        this.textureHeight = textureHeight;
        this.texture = new NativeImageBackedTexture(textureWidth, textureHeight, false);
        this.textureId = client.getTextureManager().registerDynamicTexture(debugName, texture);
        this.lodCache = new AsyncLodCache();
        this.rasterArgb = new int[textureWidth * textureHeight];
        this.rasterStates = new byte[rasterArgb.length];
        clear();
    }

    public BuildResult rebuild(
            MapTileProvider provider,
            String profileId,
            String dimensionId,
            MapLayer layer,
            double centerX,
            double centerZ,
            double blocksPerPixel,
            boolean circular
    ) {
        return rebuild(
                provider, profileId, dimensionId, layer, centerX, centerZ,
                blocksPerPixel, circular, false
        );
    }

    public BuildResult rebuild(
            MapTileProvider provider,
            String profileId,
            String dimensionId,
            MapLayer layer,
            double centerX,
            double centerZ,
            double blocksPerPixel,
            boolean circular,
            boolean circularBorder
    ) {
        assertOpen();
        Objects.requireNonNull(provider, "provider");
        int lodScale = selectLodScale(blocksPerPixel);
        NativeImage image = Objects.requireNonNull(texture.getImage(), "map texture image");
        Map<MapTileKey, TilePixels> tiles = new HashMap<>();
        Set<MapTileKey> requested = new HashSet<>();
        int explored = 0;
        double radiusSquared = Math.pow(Math.min(textureWidth, textureHeight) * 0.5, 2.0);
        double borderRadiusSquared = Math.pow(Math.max(0.0D,
                Math.min(textureWidth, textureHeight) * 0.5D - 1.5D), 2.0D);

        for (int pixelZ = 0; pixelZ < textureHeight; pixelZ++) {
            for (int pixelX = 0; pixelX < textureWidth; pixelX++) {
                int pixelIndex = pixelZ * textureWidth + pixelX;
                if (circular) {
                    double dx = pixelX + 0.5 - textureWidth * 0.5;
                    double dz = pixelZ + 0.5 - textureHeight * 0.5;
                    if (dx * dx + dz * dz > radiusSquared) {
                        rasterArgb[pixelIndex] = 0x00000000;
                        rasterStates[pixelIndex] = CaveReadabilityRaster.PROTECTED;
                        continue;
                    }
                    if (circularBorder && dx * dx + dz * dz >= borderRadiusSquared) {
                        rasterArgb[pixelIndex] = 0xFF708090;
                        rasterStates[pixelIndex] = CaveReadabilityRaster.PROTECTED;
                        continue;
                    }
                }
                int blockX = floorToInt(centerX + (pixelX + 0.5 - textureWidth * 0.5) * blocksPerPixel);
                int blockZ = floorToInt(centerZ + (pixelZ + 0.5 - textureHeight * 0.5) * blocksPerPixel);
                MapTileKey key = MapTileKey.forBlock(profileId, dimensionId, layer, blockX, blockZ);
                TilePixels tile = tiles.computeIfAbsent(key, candidate -> activeTile(provider, candidate, lodScale));
                if (!tile.present()) {
                    requested.add(key);
                    rasterArgb[pixelIndex] = 0xFF000000;
                    rasterStates[pixelIndex] = CaveReadabilityRaster.PROTECTED;
                    continue;
                }
                int localX = key.localX(blockX);
                int localZ = key.localZ(blockZ);
                boolean exploredSample = tile.exploredAt(localX, localZ);
                rasterArgb[pixelIndex] = exploredSample ? tile.argbAt(localX, localZ) : 0xFF000000;
                rasterStates[pixelIndex] = exploredSample
                        ? CaveReadabilityRaster.SOURCE
                        : CaveReadabilityRaster.ELIGIBLE;
                if (exploredSample) {
                    explored++;
                }
            }
        }
        if (CaveReadabilityRaster.appliesTo(layer)) {
            CaveReadabilityRaster.apply(rasterArgb, rasterStates, textureWidth, textureHeight);
        }
        for (int pixelZ = 0; pixelZ < textureHeight; pixelZ++) {
            for (int pixelX = 0; pixelX < textureWidth; pixelX++) {
                image.setColorArgb(pixelX, pixelZ, rasterArgb[pixelZ * textureWidth + pixelX]);
            }
        }
        int centerTileX = Math.floorDiv(floorToInt(centerX), MapConstants.TILE_SIZE);
        int centerTileZ = Math.floorDiv(floorToInt(centerZ), MapConstants.TILE_SIZE);
        requested.stream()
                .sorted(Comparator.comparingLong(key -> tileDistanceSquared(key, centerTileX, centerTileZ)))
                .limit(MAXIMUM_REQUESTS_PER_BUILD)
                .forEach(provider::request);
        if (tiles.size() > MAXIMUM_CONSIDERED_TILES_PER_BUILD) {
            throw new IllegalStateException("Map canvas exceeded its bounded tile consideration budget");
        }
        texture.upload();
        return new BuildResult(explored, Math.min(requested.size(), MAXIMUM_REQUESTS_PER_BUILD), tiles.size());
    }

    public void draw(DrawContext context, int x, int y, int width, int height, int opacity) {
        assertOpen();
        int alpha = Math.max(0, Math.min(255, opacity));
        context.drawTexture(
                RenderLayer::getGuiTextured,
                textureId,
                x,
                y,
                0.0F,
                0.0F,
                width,
                height,
                textureWidth,
                textureHeight,
                textureWidth,
                textureHeight,
                alpha << 24 | 0x00FFFFFF
        );
    }

    public void clear() {
        assertOpen();
        NativeImage image = Objects.requireNonNull(texture.getImage(), "map texture image");
        image.fillRect(0, 0, textureWidth, textureHeight, 0xFF000000);
        texture.upload();
    }

    public int textureWidth() {
        return textureWidth;
    }

    public int textureHeight() {
        return textureHeight;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        lodCache.close();
        client.getTextureManager().destroyTexture(textureId);
    }

    private void assertOpen() {
        if (closed) {
            throw new IllegalStateException("Map texture canvas is closed");
        }
    }

    static int selectLodScale(double blocksPerPixel) {
        if (!Double.isFinite(blocksPerPixel)
                || blocksPerPixel <= 0.0
                || blocksPerPixel > MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL) {
            throw new IllegalArgumentException("blocksPerPixel must be finite and within (0, 32]");
        }
        if (blocksPerPixel >= 8.0D) {
            return 8;
        }
        if (blocksPerPixel >= 4.0D) {
            return 4;
        }
        if (blocksPerPixel >= 2.0D) {
            return 2;
        }
        return 1;
    }

    private TilePixels activeTile(MapTileProvider provider, MapTileKey key, int lodScale) {
        Optional<MapTileSnapshot> active = provider.active(key);
        if (active.isEmpty() || !active.get().key().equals(key)) {
            return TilePixels.missing();
        }
        MapTileSnapshot snapshot = active.get();
        LodLevel lod = lodScale == 1
                ? null
                : lodCache.getOrSchedule(snapshot, lodScale).orElse(null);
        return TilePixels.active(snapshot, lod);
    }

    private static int floorToInt(double value) {
        if (value <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (value >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) Math.floor(value);
    }

    private static long tileDistanceSquared(MapTileKey key, int centerTileX, int centerTileZ) {
        long dx = (long) key.tileX() - centerTileX;
        long dz = (long) key.tileZ() - centerTileZ;
        return dx * dx + dz * dz;
    }

    private static final class TilePixels {
        private static final TilePixels MISSING = new TilePixels(null, null);

        private final MapTileSnapshot base;
        private final LodLevel lod;

        private TilePixels(MapTileSnapshot base, LodLevel lod) {
            this.base = base;
            this.lod = lod;
        }

        private static TilePixels missing() {
            return MISSING;
        }

        private static TilePixels active(MapTileSnapshot base, LodLevel lod) {
            return new TilePixels(Objects.requireNonNull(base, "base"), lod);
        }

        private boolean present() {
            return base != null;
        }

        private boolean exploredAt(int localX, int localZ) {
            return lod == null
                    ? base.exploredAt(localX, localZ)
                    : lod.exploredAt(localX / lod.scale(), localZ / lod.scale());
        }

        private int argbAt(int localX, int localZ) {
            return lod == null
                    ? base.argbAt(localX, localZ)
                    : lod.argbAt(localX / lod.scale(), localZ / lod.scale());
        }
    }

    public record BuildResult(int exploredPixels, int requestedTiles, int consideredTiles) {
    }
}
