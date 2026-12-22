package test.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionStructure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import test.MansionTrial;

@Mixin(WoodlandMansionStructure.class)
abstract class MansionFoundation {
    @WrapOperation(method = "afterPlace", require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/WorldGenLevel;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"))
    private boolean track(WorldGenLevel level, BlockPos pos, BlockState block, int flags, Operation<Boolean> original) {
        boolean placed = original.call(level, pos, block, flags);
        if (placed) MansionTrial.foundation(pos.immutable());
        return placed;
    }
}
