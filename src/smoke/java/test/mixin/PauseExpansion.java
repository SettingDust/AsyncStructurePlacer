package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import test.CancellationChecks;

@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
abstract class PauseExpansion {
    @Inject(method = "tryPlacingChildren", at = @At("RETURN"), require = 1)
    private void afterParent(CallbackInfo ci) {
        CancellationChecks.afterParent();
    }
}
