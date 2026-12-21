package test.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import test.Route;

@Mixin(GenerationChunkHolder.class)
abstract class RouteRequest {
    @Inject(method = "scheduleChunkGenerationTask", at = @At("HEAD"), require = 1)
    private void observe(ChunkStatus status, ChunkMap map, CallbackInfoReturnable<?> ci) {
        if (!Route.active() || !status.isOrAfter(ChunkStatus.FEATURES)) return;
        var pos = ((GenerationChunkHolder)(Object)this).getPos();
        var stages = Route.stages(pos);
        if (stages != null) stages.request(pos, status);
    }
}