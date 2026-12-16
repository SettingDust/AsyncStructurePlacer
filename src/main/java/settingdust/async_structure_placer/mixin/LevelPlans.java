package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.PlanOwner;
import settingdust.async_structure_placer.WorldPlans;

@Mixin(ServerLevel.class)
abstract class LevelPlans implements PlanOwner {
    @Unique private WorldPlans asp$plans;

    @Override public synchronized WorldPlans aspPlans() {
        if (asp$plans == null) asp$plans = new WorldPlans((ServerLevel) (Object) this);
        return asp$plans;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void asp$close(CallbackInfo ci) {
        if (asp$plans != null) asp$plans.close();
    }
}
