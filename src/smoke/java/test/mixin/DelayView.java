package test.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.WorldPlans;
import test.Probe;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Mixin(value = WorldPlans.class, remap = false)
abstract class DelayView {
    @ModifyReturnValue(method = "prepareView", at = @At("RETURN"), require = 1)
    private CompletableFuture<List<StructureStart>> delay(CompletableFuture<List<StructureStart>> result, ChunkAccess chunk) {
        if (!chunk.getPos().equals(Probe.delayed)) return result;
        return result.thenApplyAsync(starts -> {
            if (chunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_REFERENCES)) {
                throw new AssertionError("references published before the plan completed");
            }
            Probe.checked = true;
            return starts;
        }, CompletableFuture.delayedExecutor(150, TimeUnit.MILLISECONDS));
    }
}
