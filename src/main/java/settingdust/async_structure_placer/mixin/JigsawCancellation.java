package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.PlanningCancellation;

@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
abstract class JigsawCancellation {
    @Inject(method = "tryPlacingChildren", at = @At("HEAD"))
    private void asp$checkCancellation(CallbackInfo ci) {
        PlanningCancellation.check();
    }
}
