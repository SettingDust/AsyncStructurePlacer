package test.mixin;

import java.util.List;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import test.JigsawBaseline;

// Placer is package-private. Observe its first return before children add junctions.
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
abstract class VanillaExpansion {
    @Shadow @Final private List<? super PoolElementStructurePiece> pieces;
    @Shadow @Final private RandomSource random;

    @Inject(method = "tryPlacingChildren", at = @At("RETURN"), require = 1)
    private void asp$observe(CallbackInfo ci) {
        JigsawBaseline.firstLayer(pieces, random, false);
    }
}
