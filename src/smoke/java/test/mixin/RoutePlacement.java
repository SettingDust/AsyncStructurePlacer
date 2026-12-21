package test.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StructureStart.class)
abstract class RoutePlacement {
    @Inject(method = "placeInChunk", at = @At("HEAD"), require = 1)
    private void track(CallbackInfo ci, @Local(argsOnly = true) ChunkPos pos) {
        test.Route.placed((StructureStart)(Object)this, pos);
    }
}