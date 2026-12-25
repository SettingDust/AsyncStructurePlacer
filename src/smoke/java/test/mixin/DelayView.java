package test.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import settingdust.async_structure_placer.RemoteView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.WorldPlans;
import test.Probe;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Mixin(value = WorldPlans.class, remap = false)
abstract class DelayView {
    @ModifyReturnValue(method = "prepareStarts", at = @At("RETURN"), require = 1)
    private CompletableFuture<?> observeStarts(CompletableFuture<?> future, ChunkAccess chunk,
            settingdust.async_structure_placer.PlanCache<?, ?>.Starts owners,
            @org.spongepowered.asm.mixin.injection.Coerce Object catalog) {
        return test.DemandTrial.ENABLED ? test.DemandTrial.observeStarts(chunk, future) : future;
    }

    @ModifyReturnValue(method = "prepareView", at = @At("RETURN"), require = 1)
    private CompletableFuture<RemoteView> delay(CompletableFuture<RemoteView> result, ChunkAccess chunk) {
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
