package settingdust.async_structure_placer.v1_21.mixin;

import com.llamalad7.mixinextras.injector.ModifyReceiver;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(StructureManager.class)
public class StructureManagerMixin {
    /**
     * Modify receiver to use ServerLevel instead of WorldGenRegion when chunk is out of bounds
     * This prevents "Requested chunk unavailable during world generation" errors
     */
    @ModifyReceiver(
            method = "fillStartsForStructure",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/LevelAccessor;getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;)Lnet/minecraft/world/level/chunk/ChunkAccess;"
            )
    )
    private LevelAccessor async_structure_placer$useServerLevelForChunk(
            LevelAccessor original,
            int x,
            int z,
            ChunkStatus status
    ) {
        // If the level is WorldGenRegion and chunk is out of bounds, use ServerLevel
        if (original instanceof WorldGenRegion worldGenRegion) {
            if (!worldGenRegion.hasChunk(x, z)) {
                return worldGenRegion.getLevel();
            }
        }
        return original;
    }
}
