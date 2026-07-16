package com.zoyluo.minecraftmap.mixin;

import com.zoyluo.minecraftmap.capture.MapDirtyBridge;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientWorld.class)
abstract class ClientWorldDirtyMixin {
    @Inject(
            method = "setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;II)Z",
            at = @At("RETURN"),
            require = 1
    )
    private void minecraftMap$markChangedBlock(
            BlockPos position,
            BlockState state,
            int flags,
            int maximumUpdateDepth,
            CallbackInfoReturnable<Boolean> callback
    ) {
        if (callback.getReturnValueZ()) {
            MapDirtyBridge.markDirty((ClientWorld) (Object) this, position);
        }
    }
}
