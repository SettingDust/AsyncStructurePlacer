package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import test.PlacementTimes;

@Mixin(value = settingdust.async_structure_placer.PieceIndex.class, remap = false)
abstract class PlacementIndex {
    @Inject(method = "candidates", at = @At("HEAD"), require = 1)
    private void candidatesHEAD(CallbackInfoReturnable<java.util.List<?>> ci) {
        PlacementTimes.enter(1);
    }
    @Inject(method = "candidates", at = @At("RETURN"), require = 1)
    private void candidatesRETURN(CallbackInfoReturnable<java.util.List<?>> ci) {
        PlacementTimes.leave(1, ci.getReturnValue().size());
    }
}