package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.injection.At;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.LocalView;
import java.util.List;
import java.util.ArrayList;
import java.util.function.Predicate;

@Mixin(StructureManager.class)
abstract class StructureQueries {
    @Shadow @Final private LevelAccessor level;

    @ModifyReturnValue(method = "startsForStructure(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Predicate;)Ljava/util/List;", at = @At("RETURN"))
    private List<StructureStart> asp$terrain(List<StructureStart> local, ChunkPos pos, Predicate<Structure> filter) {
        return asp$merge(local, pos, filter);
    }

    @ModifyReturnValue(method = "startsForStructure(Lnet/minecraft/core/SectionPos;Lnet/minecraft/world/level/levelgen/structure/Structure;)Ljava/util/List;", at = @At("RETURN"))
    private List<StructureStart> asp$placement(List<StructureStart> local, SectionPos pos, Structure structure) {
        return asp$merge(local, pos.chunk(), candidate -> candidate == structure);
    }

    @Unique
    private List<StructureStart> asp$merge(List<StructureStart> local, ChunkPos pos, Predicate<Structure> filter) {
        if (!(level instanceof WorldGenRegion region)) return local;
        var extra = ((LocalView) region.getChunk(pos.x, pos.z)).aspStarts();
        if (extra.isEmpty()) return local;
        var result = new ArrayList<>(local);
        for (var start : extra) {
            if (filter.test(start.getStructure())) result.add(start);
        }
        return result;
    }
}
