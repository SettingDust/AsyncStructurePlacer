package settingdust.async_structure_placer.asyncjigsaw.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.asyncjigsaw.StreamingPlacer;
import settingdust.async_structure_placer.util.ChunkAdapter;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    
    @Inject(method = "onChunkLoaded", at = @At("TAIL"))
    private void async_structure_placer$onChunkLoaded(ChunkAccess chunk, CallbackInfo ci) {
        ServerLevel level = (ServerLevel) (Object) this;
        
        // Only trigger after structure generation phase
        if (ChunkAdapter.checkStructureStartsOrAfter(chunk)) {
            StreamingPlacer.onChunkLoad(level, chunk);
        }
    }
}
