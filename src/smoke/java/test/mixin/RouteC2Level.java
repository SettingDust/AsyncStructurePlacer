package test.mixin;

import net.minecraft.server.level.ChunkLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import test.Route;

// Optional C2ME rewrite. This observes ticket demand, not scheduler admission.
@Pseudo
@Mixin(targets = "com.ishland.c2me.rewrites.chunksystem.common.TheChunkSystem", remap = false)
abstract class RouteC2Level {
    @Inject(method = "vanillaIf$setLevel", at = @At("HEAD"), require = 1)
    private void observe(long key, int level, CallbackInfoReturnable<?> ci) {
        if (!Route.active() || level > ChunkLevel.byStatus(ChunkStatus.FEATURES)) return;
        var stages = Route.stages(new ChunkPos(key));
        if (stages != null) stages.level(key);
    }
}