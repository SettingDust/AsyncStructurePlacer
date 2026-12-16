package settingdust.async_structure_placer.mixin;

import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import settingdust.async_structure_placer.JigsawRange;

@Mixin(JigsawStructure.class)
abstract class JigsawLimits implements JigsawRange {
    @Shadow @Final private int maxDistanceFromCenter;

    @Override public int aspDistance() { return maxDistanceFromCenter; }

    @ModifyConstant(method = "lambda$static$10", constant = @Constant(intValue = 128))
    private static int asp$distance(int original) { return 256; }

    @ModifyConstant(method = "lambda$static$10", constant = @Constant(intValue = 20))
    private static int asp$depth(int original) { return 32; }

    @ModifyConstant(method = "verifyRange", constant = @Constant(intValue = 128))
    private static int asp$withTerrain(int original) { return 256 + 12; }
}
