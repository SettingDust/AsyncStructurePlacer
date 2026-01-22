package settingdust.async_structure_placer.v1_20.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawStructure;

/**
 * Modify ChunkSerializer to allow larger structure reference distances for async structures
 */
@Mixin(ChunkSerializer.class)
public class ChunkSerializerMixin {
    @Unique
    private static final ThreadLocal<Structure> currentStructure = ThreadLocal.withInitial(() -> null);

    /**
     * Capture structure before lambda execution
     */
    @ModifyVariable(method = "unpackStructureReferences", at = @At(value = "STORE"))
    private static Structure captureStructure(Structure structure) {
        currentStructure.set(structure);
        return structure;
    }

    /**
     * Modify max reference distance based on structure type
     * - AsyncJigsawStructure: 32 chunks
     * - Other structures: 8 chunks (vanilla)
     */
    @ModifyExpressionValue(
            method = "lambda$unpackStructureReferences$11",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/ChunkPos;getChessboardDistance(Lnet/minecraft/world/level/ChunkPos;)I"
            )
    )
    private static int modifyMaxReferenceDistance(int distance) {
        Structure structure = currentStructure.get();
        if (structure instanceof AsyncJigsawStructure) {
            // For async structures, allow up to 32 chunks
            // Return 0 if within limit to pass the "> 8" check
            return distance <= 32 ? 0 : distance;
        }
        
        // For vanilla structures, return actual distance (original behavior)
        return distance;
    }
}
