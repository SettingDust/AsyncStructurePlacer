package test.mixin;

import kotlin.jvm.functions.Function1;
import kotlinx.coroutines.Deferred;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.PlanCache;
import test.MansionTrial;

@Mixin(value = PlanCache.class, remap = false)
abstract class MansionCache {
    @com.llamalad7.mixinextras.injector.ModifyReturnValue(method = "contains", at = @At("RETURN"), require = 1)
    private boolean reserved(boolean present, Object key) {
        if (present && test.LocalMansions.ENABLED) test.LocalMansions.observedPrediction(key);
        return present;
    }

    @com.llamalad7.mixinextras.injector.ModifyReturnValue(method = "claim", at = @At("RETURN"), require = 1)
    private Deferred<?> local(Deferred<?> task, Object key) {
        if (test.DemandTrial.ENABLED) return test.DemandTrial.claim(key, task);
        if (test.RangeTrial.ENABLED) {
            test.RangeTrial.demand(key, task);
            return task;
        }
        return test.LocalMansions.claim(key, task);
    }

    @Inject(method = "request(Ljava/lang/Object;ZLkotlin/jvm/functions/Function1;)Lkotlinx/coroutines/Deferred;",
            at = @At("RETURN"), require = 1)
    private void observe(Object key, boolean demand, Function1<?, ?> compute, CallbackInfoReturnable<Deferred<?>> ci) {
        if (test.RangeTrial.ENABLED) test.RangeTrial.submitted(key, demand, ci.getReturnValue());
        else MansionTrial.request(key, demand, ci.getReturnValue());
    }
}
