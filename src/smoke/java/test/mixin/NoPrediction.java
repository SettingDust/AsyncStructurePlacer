package test.mixin;

import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import settingdust.async_structure_placer.WorldPlans;
import test.RemoteTrial;

@Mixin(value = WorldPlans.class, remap = false)
abstract class NoPrediction {
    @Inject(method = "predict", at = @At("HEAD"), cancellable = true, require = 1)
    private void disable(CallbackInfo ci) { if (!RemoteTrial.predictingDuringReload()) ci.cancel(); }

    @Inject(method = "request", at = @At("HEAD"), require = 1)
    private void observe(@Coerce Object group, ChunkPos pos, boolean demand, CallbackInfoReturnable<?> ci) {
        RemoteTrial.requested(demand);
    }
}
