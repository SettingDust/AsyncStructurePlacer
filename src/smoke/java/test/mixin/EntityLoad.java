package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import test.EntityTimes;

@Mixin(net.minecraft.world.entity.Entity.class)
abstract class EntityLoad {
    @Inject(method = "load", at = @At("HEAD"), require = 1)
    private void beforeLoad(CallbackInfo ci) { EntityTimes.load(true); }

    @Inject(method = "load", at = @At("RETURN"), require = 1)
    private void afterLoad(CallbackInfo ci) { EntityTimes.load(false); }
}