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
import test.Route;
import java.util.function.Predicate;

@Mixin(Structure.class)
abstract class RouteLayout {
    @WrapMethod(method = "generate", require = 1)
    private StructureStart asp$layout(RegistryAccess registry, ChunkGenerator generator, BiomeSource biomes,
            RandomState state, StructureTemplateManager templates, long seed, ChunkPos pos, int references,
            LevelHeightAccessor level, Predicate<Holder<Biome>> valid, Operation<StructureStart> original) {
        if (test.ExpiryTrial.active()) return test.ExpiryTrial.generate(pos, () -> original.call(
                registry, generator, biomes, state, templates, seed, pos, references, level, valid));
        return Route.generate((Structure)(Object)this, pos,
                () -> original.call(registry, generator, biomes, state, templates, seed, pos, references, level, valid));
    }
}
