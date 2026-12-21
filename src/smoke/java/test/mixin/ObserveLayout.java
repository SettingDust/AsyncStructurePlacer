package test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import test.CancellationChecks;
import java.util.function.Predicate;

@Mixin(Structure.class)
abstract class ObserveLayout {
    @WrapMethod(method = "generate", require = 1)
    private StructureStart asp$layout(RegistryAccess registry, ChunkGenerator generator, BiomeSource biomes,
            RandomState state, StructureTemplateManager templates, long seed, ChunkPos pos, int references,
            LevelHeightAccessor level, Predicate<Holder<Biome>> valid, Operation<StructureStart> original) {
        return CancellationChecks.observe(pos, () -> original.call(
                registry, generator, biomes, state, templates, seed, pos, references, level, valid));
    }
}
