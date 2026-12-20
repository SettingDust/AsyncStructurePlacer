package settingdust.async_structure_placer.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.SplineMappings;

@Mixin(DensityFunctions.Spline.Coordinate.class)
abstract class SplineCoordinate {
    @WrapOperation(method = "mapAll", require = 1, allow = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/DensityFunction;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunction;"))
    private DensityFunction asp$mapCoordinate(DensityFunction source, DensityFunction.Visitor visitor, Operation<DensityFunction> original) {
        var mappings = SplineMappings.current();
        if (mappings == null) return original.call(source, visitor);
        return mappings.map(source, visitor, original);
    }
}
