package settingdust.async_structure_placer.v1_21.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.util.AsyncStructureContext;

@Mixin(ConfiguredFeature.class)
public class ConfiguredFeatureMixin {
    @WrapOperation(method = "place", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/feature/Feature;place(Lnet/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration;Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean async_structure_placer$trackFeature(
        net.minecraft.world.level.levelgen.feature.Feature instance,
        net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration config,
        WorldGenLevel level,
        ChunkGenerator chunkGenerator,
        RandomSource random,
        BlockPos pos,
        Operation<Boolean> original
    ) {
        WorldGenLevel previous = AsyncStructureContext.INSTANCE.getPlacingFeatureLevel().get();
        AsyncStructureContext.INSTANCE.getPlacingFeatureLevel().set(level);
        try {
            return original.call(instance, config, level, chunkGenerator, random, pos);
        } finally {
            if (previous != null) {
                AsyncStructureContext.INSTANCE.getPlacingFeatureLevel().set(previous);
            } else {
                AsyncStructureContext.INSTANCE.getPlacingFeatureLevel().remove();
            }
        }
    }
}
