package test.mixin;

import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import test.RemoteTrial;

@Mixin(StructureTemplateManager.class)
abstract class ReloadWindow {
    @Inject(method = "onResourceManagerReload", at = @At("HEAD"), require = 1)
    private void predictBeforeClear(CallbackInfo ci) throws Exception {
        RemoteTrial.beforeTemplateClear();
    }
}
