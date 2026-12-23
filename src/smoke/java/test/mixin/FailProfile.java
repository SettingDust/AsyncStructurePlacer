package test.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.StructureProfile;
import settingdust.async_structure_placer.StructureProfileKt;
import test.RecoveryTrial;

@Mixin(value = StructureProfileKt.class, remap = false)
abstract class FailProfile {
    @Inject(method = "jigsawProfile", at = @At("HEAD"), require = 1)
    private static void failVillage(Structure structure, ServerLevel level, CallbackInfoReturnable<StructureProfile> ci) {
        RecoveryTrial.checkProfile(level, structure);
    }
}
