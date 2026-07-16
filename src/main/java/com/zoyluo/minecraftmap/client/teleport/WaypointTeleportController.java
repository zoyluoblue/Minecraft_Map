package com.zoyluo.minecraftmap.client.teleport;

import com.zoyluo.minecraftmap.waypoint.Waypoint;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;

import java.util.Locale;
import java.util.Objects;

public final class WaypointTeleportController {
    public enum Availability {
        AVAILABLE("screen.minecraft_map.teleport.available"),
        FAIR_PLAY("screen.minecraft_map.teleport.disabled.fair_play"),
        DISCONNECTED("screen.minecraft_map.teleport.disabled.disconnected"),
        OTHER_DIMENSION("screen.minecraft_map.teleport.disabled.dimension"),
        NO_PERMISSION("screen.minecraft_map.teleport.disabled.permission"),
        INVALID_COORDINATES("screen.minecraft_map.teleport.disabled.invalid_coordinates");

        private final String translationKey;

        Availability(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    public Availability availability(MinecraftClient client, Waypoint waypoint, boolean fairPlay) {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(waypoint, "waypoint");
        return availability(client, waypoint.dimensionId(), fairPlay);
    }

    public Availability availability(MinecraftClient client, String dimensionId, boolean fairPlay) {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(dimensionId, "dimensionId");
        if (fairPlay) {
            return Availability.FAIR_PLAY;
        }
        ClientPlayNetworkHandler network = client.getNetworkHandler();
        if (client.player == null || client.world == null || network == null) {
            return Availability.DISCONNECTED;
        }
        String currentDimension = client.world.getRegistryKey().getValue().toString();
        if (!currentDimension.equals(dimensionId)) {
            return Availability.OTHER_DIMENSION;
        }
        return network.getCommandDispatcher().getRoot().getChild("tp") == null
                ? Availability.NO_PERMISSION
                : Availability.AVAILABLE;
    }

    public Availability availability(
            MinecraftClient client,
            String dimensionId,
            double x,
            double y,
            double z,
            boolean fairPlay
    ) {
        if (!validCoordinate(x) || !validCoordinate(y) || !validCoordinate(z)) {
            return Availability.INVALID_COORDINATES;
        }
        return availability(client, dimensionId, fairPlay);
    }

    public Availability teleport(MinecraftClient client, Waypoint waypoint, boolean fairPlay) {
        Objects.requireNonNull(waypoint, "waypoint");
        return teleport(client, waypoint.dimensionId(), waypoint.x(), waypoint.y(), waypoint.z(), fairPlay);
    }

    public Availability teleport(
            MinecraftClient client,
            String dimensionId,
            double x,
            double y,
            double z,
            boolean fairPlay
    ) {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(dimensionId, "dimensionId");
        Availability availability = availability(client, dimensionId, x, y, z, fairPlay);
        if (availability != Availability.AVAILABLE) {
            return availability;
        }
        String command = commandForCoordinates(x, y, z);
        client.getNetworkHandler().sendChatCommand(command);
        return Availability.AVAILABLE;
    }

    static String commandForCoordinates(double x, double y, double z) {
        if (!validCoordinate(x) || !validCoordinate(y) || !validCoordinate(z)) {
            throw new IllegalArgumentException("Coordinates are invalid or outside the supported range");
        }
        return String.format(Locale.ROOT, "tp %.3f %.3f %.3f", x, y, z);
    }

    private static boolean validCoordinate(double value) {
        return Double.isFinite(value) && Math.abs(value) <= 30_000_000.0D;
    }
}
