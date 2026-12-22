package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.WorldPlans;
import test.Route;

@Mixin(value = WorldPlans.class, remap = false)
abstract class RoutePrediction {
    @Inject(method = {"prepareStarts", "prepareView", "restoreView"}, at = @At("RETURN"), require = 3)
    private void pending(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.concurrent.CompletableFuture<?>> ci) {
        var task = test.RouteQueue.CURRENT.get();
        if (task != null) task.plans(ci.getReturnValue());
    }

    @Inject(method = "targets", at = @At("HEAD"), require = 1)
    private void startRanking(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<?> ci) {
        test.RouteCost.beginRank();
    }

    @Inject(method = "targets", at = @At("RETURN"), cancellable = true, require = 1)
    private void select(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.Set<?>> ci) {
        test.RouteCost.endRank();
        Route.ranked(ci.getReturnValue().size());
        if (test.ExpiryTrial.active()) ci.setReturnValue(test.ExpiryTrial.select(ci.getReturnValue()));
        else if (Route.active()) test.AdmissionTrace.event("rank", ci.getReturnValue());
    }

    @Inject(method = "predict", at = @At("HEAD"), cancellable = true, require = 1)
    private void disable(java.util.Set<net.minecraft.world.level.ChunkPos> players, CallbackInfo ci) {
        Route.snapshot(players);
        if (Route.OFF) ci.cancel();
    }
}
