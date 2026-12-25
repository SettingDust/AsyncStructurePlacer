package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import test.CancellationChecks;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import settingdust.async_structure_placer.JigsawExpansion;
import test.JigsawBaseline;

@Mixin(value = JigsawExpansion.class, remap = false)
abstract class PauseExpansion {
    @Shadow @Final private java.util.ArrayList<?> pieces;
    @Shadow @Final private WorldgenRandom random;
    @Shadow @Final private net.minecraft.world.level.levelgen.structure.Structure.GenerationContext input;

    @Inject(method = "expand", at = @At("RETURN"), require = 1)
    private void afterParent(CallbackInfo ci) {
        CancellationChecks.afterParent();
        test.ParallelVillages.afterParent(input.chunkPos(), this);
        if (Boolean.getBoolean("asp.jigsawBaseline")) JigsawBaseline.firstLayer(pieces, random, true);
    }
}
