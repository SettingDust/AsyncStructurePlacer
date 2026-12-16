package settingdust.async_structure_placer.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.LocalView;
import settingdust.async_structure_placer.QueryReferences;
import java.util.Map;
import java.util.function.Consumer;

@Mixin(StructureManager.class)
abstract class StructureQueries {
    @WrapOperation(method = {
            "startsForStructure(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Predicate;)Ljava/util/List;",
            "getAllStructuresAt"
    }, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getAllReferences()Ljava/util/Map;"), require = 2)
    private Map<Structure, LongSet> asp$all(ChunkAccess chunk, Operation<Map<Structure, LongSet>> original) {
        return QueryReferences.merge(original.call(chunk), ((LocalView) chunk).aspStarts());
    }

    @WrapOperation(method = "startsForStructure(Lnet/minecraft/core/SectionPos;Lnet/minecraft/world/level/levelgen/structure/Structure;)Ljava/util/List;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getReferencesForStructure(Lnet/minecraft/world/level/levelgen/structure/Structure;)Lit/unimi/dsi/fastutil/longs/LongSet;"))
    private LongSet asp$single(ChunkAccess chunk, Structure structure, Operation<LongSet> original) {
        return QueryReferences.merge(original.call(chunk, structure), structure, ((LocalView) chunk).aspStarts());
    }

    @WrapOperation(method = "hasAnyStructureAt",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkAccess;hasAnyStructureReferences()Z"))
    private boolean asp$any(ChunkAccess chunk, Operation<Boolean> original) {
        return original.call(chunk) || !((LocalView) chunk).aspStarts().isEmpty();
    }

    @WrapMethod(method = "fillStartsForStructure")
    private void asp$fill(Structure structure, LongSet refs, Consumer<StructureStart> output, Operation<Void> original) {
        if (refs instanceof QueryReferences query) {
            query.fill(structure, local -> original.call(structure, local, output), output);
        } else {
            original.call(structure, refs, output);
        }
    }
}
