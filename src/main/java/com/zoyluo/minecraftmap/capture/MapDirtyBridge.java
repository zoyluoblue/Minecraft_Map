package com.zoyluo.minecraftmap.capture;

import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;

import java.util.Objects;
import java.util.function.BiConsumer;

/** The only facade visible to the narrow client-world Mixin. */
public final class MapDirtyBridge {
    private static final BiConsumer<ClientWorld, BlockPos> NOOP = (world, pos) -> { };
    private static volatile BiConsumer<ClientWorld, BlockPos> listener = NOOP;

    private MapDirtyBridge() {
    }

    public static void setListener(BiConsumer<ClientWorld, BlockPos> replacement) {
        listener = Objects.requireNonNull(replacement, "replacement");
    }

    public static void clearListener() {
        listener = NOOP;
    }

    public static void markDirty(ClientWorld world, BlockPos position) {
        listener.accept(world, position.toImmutable());
    }
}
