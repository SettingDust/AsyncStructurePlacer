package test.mixin;

import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import test.RouteQueue;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import test.Route;

// Optional runtime module, absent from the normal smoke classpath.
@Pseudo
@Mixin(targets = "com.ishland.c2me.base.common.scheduler.ScheduledTask", remap = false)
abstract class RouteTask implements RouteQueue.Tracked {
    @Unique private RouteQueue aspSmokeTrace;

    @Inject(method = "<init>", at = @At("RETURN"), require = 1)
    private void track(CallbackInfo ci, @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) long pos) {
        if (Route.active() && Route.stages(new net.minecraft.world.level.ChunkPos(pos)) != null)
            aspSmokeTrace = new RouteQueue();
    }

    @Override public RouteQueue aspSmokeQueue() { return aspSmokeTrace; }

    @WrapMethod(method = "run", require = 1)
    private void runTracked(Runnable release, Operation<Void> original) {
        var previous = RouteQueue.CURRENT.get();
        RouteQueue.CURRENT.set(aspSmokeTrace);
        if (aspSmokeTrace != null) aspSmokeTrace.enter();
        try { original.call(release); }
        finally {
            if (previous == null) RouteQueue.CURRENT.remove();
            else RouteQueue.CURRENT.set(previous);
        }
    }
}
