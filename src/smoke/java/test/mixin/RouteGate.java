package test.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import kotlinx.coroutines.sync.Semaphore;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.PlanCache;
import settingdust.async_structure_placer.Predictions;
import test.AdmissionTrace;

// One sequential candidate loop per dimension, including across coroutine resumptions.
@Mixin(targets = "settingdust.async_structure_placer.Predictions$1", remap = false)
abstract class RouteGate {
    @WrapOperation(method = "invokeSuspend", require = 1, at = @At(value = "INVOKE",
            target = "Lsettingdust/async_structure_placer/PlanCache;contains(Ljava/lang/Object;)Z"))
    private boolean candidate(PlanCache<?, ?> cache, Object key, Operation<Boolean> original) {
        boolean cached = original.call(cache, key);
        if (!cached) AdmissionTrace.event("acquire", key);
        return cached;
    }

    @Inject(method = "invokeSuspend", require = 1, at = @At(value = "INVOKE",
            target = "Lsettingdust/async_structure_placer/PlanCache;admitPrediction(Lkotlin/jvm/functions/Function0;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"))
    private void admittedSlot(CallbackInfoReturnable<?> ci) { AdmissionTrace.event("slot", null); }

    @Inject(method = "invokeSuspend", require = 1, at = @At(value = "INVOKE",
            target = "Lkotlinx/coroutines/sync/Semaphore;release()V"))
    private void skipped(CallbackInfoReturnable<?> ci) { AdmissionTrace.event("skip", null); }

    @Inject(method = "invokeSuspend$lambda$1", at = @At("HEAD"), require = 1)
    private static void release(Semaphore slots, Predictions<?> predictions, Object key, Throwable error,
                                CallbackInfoReturnable<?> ci) {
        AdmissionTrace.event("release", key);
    }
}