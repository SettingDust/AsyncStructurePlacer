package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import test.PlacementTimes;

@Mixin(value = net.minecraft.server.level.WorldGenRegion.class)
abstract class PlacementWrite {
    @Inject(method = "setBlock", at = @At("HEAD"), require = 1)
    private void setBlockHEAD(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(5);
    }
    @Inject(method = "setBlock", at = @At("RETURN"), require = 1)
    private void setBlockRETURN(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(5, ci.getReturnValueZ() ? 1 : 0);
    }
}