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
import java.util.ArrayList;

@Mixin(ChunkGenerator.class)
abstract class UnreadableStarts {
    @ModifyExpressionValue(method = "createStructures", require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;possibleStructureSets()Ljava/util/List;"))
    private List<Holder<StructureSet>> asp$skipUnreadable(List<Holder<StructureSet>> sets,
            @Local(argsOnly = true) ChunkAccess chunk) {
        var filter = (OriginFilter) chunk;
        var blocked = filter.aspBlockedSets();
        var winners = filter.aspVanillaWinners();
        if (blocked.isEmpty() && winners.isEmpty()) return sets;
        var selected = new ArrayList<Holder<StructureSet>>(sets.size());
        for (var holder : sets) {
            var key = holder.unwrapKey();
            if (key.isEmpty()) {
                selected.add(holder);
                continue;
            }
            var id = key.get().location();
            if (blocked.contains(id)) continue;
            // A later preinstalled Jigsaw may also be a losing member of this set.
            // Check only the selected member so vanilla still builds the earlier winner.
            var winner = winners.get(id);
            selected.add(winner == null ? holder : Holder.direct(
                    new StructureSet(List.of(winner), holder.value().placement())));
        }
        return selected;
    }
}
