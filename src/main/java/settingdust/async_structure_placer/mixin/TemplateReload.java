package settingdust.async_structure_placer.mixin;

import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.TemplateVersion;

@Mixin(StructureTemplateManager.class)
abstract class TemplateReload implements TemplateVersion {
    @Unique private volatile Object asp$version = new Object();

    @Override public Object aspTemplateVersion() { return asp$version; }

    // The server publishes its resource manager before the old template cache is cleared.
    @Inject(method = "onResourceManagerReload", at = @At("RETURN"))
    private void asp$reloaded(CallbackInfo ci) {
        asp$version = new Object();
    }
}
