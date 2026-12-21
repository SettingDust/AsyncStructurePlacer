package settingdust.async_structure_placer.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.Holder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.OriginFilter;

import java.util.List;

@Mixin(ChunkGenerator.class)
abstract class UnreadableStarts {
    @ModifyExpressionValue(method = "createStructures", require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;possibleStructureSets()Ljava/util/List;"))
    private List<Holder<StructureSet>> asp$skipUnreadable(List<Holder<StructureSet>> sets,
            @Local(argsOnly = true) ChunkAccess chunk) {
        var blocked = ((OriginFilter) chunk).aspBlockedSets();
        if (blocked.isEmpty()) return sets;
        return sets.stream().filter(set -> set.unwrapKey()
                .map(key -> !blocked.contains(key.location())).orElse(true)).toList();
    }
}
