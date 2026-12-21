package test.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.*;
import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.util.StaticCache2D;
import net.minecraft.server.level.GenerationChunkHolder;
import test.Route;

@Mixin(ChunkStep.class)
abstract class RouteFeatures {
    @WrapMethod(method = "apply", require = 1)
    private CompletableFuture<ChunkAccess> observe(WorldGenContext context, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        var step = (ChunkStep)(Object)this;
        var stages = Route.stages(chunk.getPos());
        var task = test.RouteQueue.CURRENT.get();
        if (task != null) task.step(chunk.getPos(), step.targetStatus());
        if (stages != null && step.targetStatus() == ChunkStatus.FEATURES) stages.task(chunk.getPos().toLong());
        long start = stages == null ? 0 : System.nanoTime();
        var result = original.call(context, cache, chunk);
        if (task != null) result.whenComplete((value, error) -> task.stepDone());
        if (stages != null || (Route.active() && step.targetStatus() == ChunkStatus.FEATURES))
            result.thenAccept(done -> {
                if (stages != null) stages.record(step, done.getPos(), start, System.nanoTime());
                if (step.targetStatus() == ChunkStatus.FEATURES) Route.feature(done.getPos());
            });
        return result;
    }
}
