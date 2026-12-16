package settingdust.async_structure_placer.mixin;

import com.google.common.collect.Maps;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(ChunkAccess.class)
public class ChunkAccessMixin {
    @Mutable
    @Shadow
    @Final
    private Map<Structure, LongSet> structuresRefences;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void async_structure_placer$concurrentMap(CallbackInfo ci) {
        structuresRefences = Maps.newConcurrentMap();
    }
}
