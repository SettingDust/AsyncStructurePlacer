package test.mixin;

import kotlin.jvm.functions.Function1;
import kotlinx.coroutines.Deferred;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.PlanCache;

@Mixin(value = PlanCache.class, remap = false)
abstract class ObserveRequests {
    @Inject(method = "request(Ljava/lang/Object;ZLkotlin/jvm/functions/Function1;)Lkotlinx/coroutines/Deferred;",
            at = @At("RETURN"), require = 1)
    private void observe(Object key, boolean demand, Function1<?, ?> compute, CallbackInfoReturnable<Deferred<?>> ci) {
        test.ParallelVillages.request(key, demand, ci.getReturnValue());
    }
}
