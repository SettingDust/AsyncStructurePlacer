package settingdust.async_structure_placer.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Mixin;
import settingdust.async_structure_placer.SplineMappings;

import java.util.OptionalInt;
import java.util.function.Predicate;

@Mixin(NoiseBasedChunkGenerator.class)
abstract class PlanningColumn {
    @WrapMethod(method = "iterateNoiseColumn")
    private OptionalInt asp$column(LevelHeightAccessor level, RandomState random, int x, int z,
                                  MutableObject<NoiseColumn> column, Predicate<BlockState> stop, Operation<OptionalInt> original) {
        var mappings = SplineMappings.current();
        if (mappings == null) return original.call(level, random, x, z, column, stop);
        return mappings.column(() -> original.call(level, random, x, z, column, stop));
    }
}
