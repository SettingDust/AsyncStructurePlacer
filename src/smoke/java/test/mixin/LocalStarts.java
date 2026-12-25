package test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.*;
import org.spongepowered.asm.mixin.Mixin;
import test.LocalMansions;

// Wrap the production STARTS wrapper, including its asynchronous prepareStarts call.
@Mixin(value = ChunkStatusTasks.class, priority = 1100)
abstract class LocalStarts {
    @WrapMethod(method = "generateStructureStarts", require = 1)
    private static CompletableFuture<ChunkAccess> track(WorldGenContext context, ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        var result = original.call(context, step, cache, chunk);
        if (test.RemoteTrial.ENABLED) test.RemoteTrial.observed(chunk.getPos(), result);
        else LocalMansions.observed(chunk.getPos(), result);
        return result;
    }
}