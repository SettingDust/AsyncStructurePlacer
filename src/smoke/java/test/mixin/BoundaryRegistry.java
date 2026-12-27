package test.mixin;

import net.minecraft.server.Bootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Bootstrap.class)
abstract class BoundaryRegistry {
    @Inject(method = "bootStrap", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/registries/BuiltInRegistries;bootStrap()V"), require = 1)
    private static void registerTest(CallbackInfo ci) { test.Boundary.register(); }
}
