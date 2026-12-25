package test.mixin;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import test.RemoteTrial;

@Mixin(ChunkAccess.class)
abstract class ObserveStartInstall {
    @Inject(method = "setStartForStructure", at = @At("RETURN"), require = 1)
    private void installed(Structure structure, StructureStart start, CallbackInfo ci) {
        RemoteTrial.installed(((ChunkAccess)(Object)this).getPos(), structure);
    }
}
