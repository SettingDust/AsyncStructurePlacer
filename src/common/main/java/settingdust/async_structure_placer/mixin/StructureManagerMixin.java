package settingdust.async_structure_placer.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(StructureManager.class)
public class StructureManagerMixin {
    @Shadow @Final private LevelAccessor level;

    /**
     * Wrap getChunk call in fillStartsForStructure to use ServerLevel instead of WorldGenRegion
     * This prevents "Requested chunk unavailable during world generation" errors
     */
    @WrapOperation(
            method = "fillStartsForStructure",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/LevelAccessor;getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;)Lnet/minecraft/world/level/chunk/ChunkAccess;"
            )
    )
    private ChunkAccess async_structure_placer$useServerLevelForChunk(
            LevelAccessor instance,
            int x,
            int z,
            ChunkStatus status,
            Operation<ChunkAccess> original
    ) {
        // If the level is WorldGenRegion, check if chunk is within region bounds
        if (instance instanceof WorldGenRegion worldGenRegion) {
            ChunkPos targetPos = new ChunkPos(x, z);
            ChunkPos regionCenter = worldGenRegion.getCenter();
            
            // WorldGenRegion typically has a size of 3x3 chunks (radius of 1 from center)
            // If chunk is outside this range, use ServerLevel to avoid cross-region access
            int deltaX = Math.abs(targetPos.x - regionCenter.x);
            int deltaZ = Math.abs(targetPos.z - regionCenter.z);
            
            if (deltaX > 1 || deltaZ > 1) {
                // Chunk is outside WorldGenRegion bounds, use ServerLevel
                ServerLevel serverLevel = worldGenRegion.getLevel();
                return serverLevel.getChunk(x, z, status);
            }
            // Chunk is within bounds, use original call
        }
        
        // Otherwise use the original call
        return original.call(instance, x, z, status);
    }
}
