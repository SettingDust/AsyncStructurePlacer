package test.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StructureStart.class)
abstract class EntityPlacement {
    @Inject(method = "placeInChunk", at = @At("HEAD"), require = 1)
    private void track(CallbackInfo ci, @Local(argsOnly = true) ChunkPos pos,
                       @Local(argsOnly = true) net.minecraft.world.level.WorldGenLevel level) {
        test.EntityTimes.begin(level, (StructureStart)(Object)this, pos);
    }

    @Inject(method = "placeInChunk", at = @At("RETURN"), require = 1)
    private void placed(CallbackInfo ci) {
        test.EntityTimes.end();
    }
}
