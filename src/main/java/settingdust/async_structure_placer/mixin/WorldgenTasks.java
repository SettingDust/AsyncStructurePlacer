package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.util.StaticCache2D;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.PlanOwner;
import settingdust.async_structure_placer.LocalView;
import java.util.concurrent.CompletableFuture;

@Mixin(ChunkStatusTasks.class)
abstract class WorldgenTasks {
    @WrapMethod(method = "generateStructureStarts")
    private static CompletableFuture<ChunkAccess> asp$starts(
            WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        if (!context.level().getServer().getWorldData().worldGenOptions().generateStructures()) {
            return original.call(context, step, cache, chunk);
        }
        return ((PlanOwner) context.level()).aspPlans().prepareStarts(chunk).thenCompose(starts -> {
            for (StructureStart start : starts) {
                if (start.isValid()) chunk.setStartForStructure(start.getStructure(), start);
            }
            // Vanilla skips sets with an existing valid start and notifies StructureCheck.
            return original.call(context, step, cache, chunk);
        });
    }

    @WrapMethod(method = {"generateStructureReferences", "loadStructureStarts"})
    private static CompletableFuture<ChunkAccess> asp$view(
            WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        var vanilla = original.call(context, step, cache, chunk);
        if (!context.level().getServer().getWorldData().worldGenOptions().generateStructures()) return vanilla;
        // Loading skips reference generation for a partially saved protochunk.
        if (step.targetStatus() == ChunkStatus.STRUCTURE_STARTS &&
                !chunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_REFERENCES)) return vanilla;
        var planner = ((PlanOwner) context.level()).aspPlans();
        var plans = chunk.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)
                ? planner.restoreView(chunk) : planner.prepareView(chunk);
        return vanilla.thenCombine(plans, (result, starts) -> {
            ((LocalView) result).aspSetStarts(starts);
            return result;
        });
    }
}
