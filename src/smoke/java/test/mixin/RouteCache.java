package test.mixin;

import kotlin.jvm.functions.Function1;
import kotlinx.coroutines.Deferred;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.PlanCache;
import test.Route;

@Mixin(value = PlanCache.class, remap = false)
abstract class RouteCache {
    @Inject(method = "admitPrediction", require = 1, at = @At(value = "INVOKE",
            target = "Lkotlinx/coroutines/CompletableDeferred;await(Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"))
    private void waiting(CallbackInfoReturnable<?> ci) { test.AdmissionTrace.event("required", null); }

    @Inject(method = "cancelPredictionsOutside", at = @At("HEAD"), cancellable = true, require = 1)
    private void control(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (test.ExpiryTrial.control() || (Route.active() && Boolean.getBoolean("asp.keepPredictions"))) ci.cancel();
    }

    @Inject(method = "request(Ljava/lang/Object;ZLkotlin/jvm/functions/Function1;)Lkotlinx/coroutines/Deferred;",
            at = @At("RETURN"), require = 1)
    private void request(Object key, boolean demand, Function1<?, ?> compute, CallbackInfoReturnable<Deferred<?>> result) {
        Route.record(key, demand, result.getReturnValue());
        if (!demand && test.ExpiryTrial.active()) test.ExpiryTrial.record(key, result.getReturnValue());
    }

    @Inject(method = "claim", at = @At("RETURN"), require = 1)
    private void claim(Object key, CallbackInfoReturnable<Deferred<?>> result) {
        Route.record(key, true, result.getReturnValue());
    }
}
