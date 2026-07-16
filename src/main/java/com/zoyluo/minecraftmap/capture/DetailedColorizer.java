package com.zoyluo.minecraftmap.capture;

import com.zoyluo.minecraftmap.map.MapSample;

public final class DetailedColorizer {
    public MapSample colorize(ChunkMapSnapshot snapshot, int localX, int localZ) {
        int index = snapshot.index(localX, localZ);
        byte flags = snapshot.flagsAt(index);
        if ((flags & MapSample.FLAG_EXPLORED) == 0) {
            return new MapSample(
                    0xFF000000,
                    snapshot.heightAt(index),
                    valueOrUnknown(snapshot.biomeIdAt(index)),
                    valueOrUnknown(snapshot.blockIdAt(index)),
                    (byte) 0,
                    flags
            );
        }

        int tint = snapshot.tintRgbAt(index);
        int color = tint >= 0 ? tint : snapshot.baseRgbAt(index);
        int west = heightAt(snapshot, localX - 1, localZ, index);
        int east = heightAt(snapshot, localX + 1, localZ, index);
        int north = heightAt(snapshot, localX, localZ - 1, index);
        int south = heightAt(snapshot, localX, localZ + 1, index);
        int eastWestSlope = west - east;
        int northSouthSlope = north - south;
        double shade = clamp(1.0 + eastWestSlope * 0.012 + northSouthSlope * 0.018, 0.76, 1.22);
        int waterDepth = Byte.toUnsignedInt(snapshot.waterDepthAt(index));
        if (waterDepth > 0) {
            shade *= clamp(1.0 - Math.min(waterDepth, 32) * 0.0125, 0.60, 1.0);
        }
        if ((flags & ChunkMapSnapshot.FLAG_ROOF) != 0) {
            shade *= 0.92;
        }

        return new MapSample(
                0xFF000000 | shadeRgb(color, shade),
                snapshot.heightAt(index),
                valueOrUnknown(snapshot.biomeIdAt(index)),
                valueOrUnknown(snapshot.blockIdAt(index)),
                snapshot.waterDepthAt(index),
                flags
        );
    }

    private static int heightAt(ChunkMapSnapshot snapshot, int x, int z, int fallbackIndex) {
        if (x < 0 || x >= ChunkMapSnapshot.WIDTH || z < 0 || z >= ChunkMapSnapshot.WIDTH) {
            return snapshot.heightAt(fallbackIndex);
        }
        int neighbor = snapshot.index(x, z);
        if ((snapshot.flagsAt(neighbor) & MapSample.FLAG_EXPLORED) == 0) {
            return snapshot.heightAt(fallbackIndex);
        }
        return snapshot.heightAt(neighbor);
    }

    private static int shadeRgb(int rgb, double factor) {
        int red = clampChannel((int) Math.round(((rgb >> 16) & 0xFF) * factor));
        int green = clampChannel((int) Math.round(((rgb >> 8) & 0xFF) * factor));
        int blue = clampChannel((int) Math.round((rgb & 0xFF) * factor));
        return (red << 16) | (green << 8) | blue;
    }

    private static int clampChannel(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String valueOrUnknown(String value) {
        return value == null || value.isBlank() ? "minecraft:unknown" : value;
    }
}
