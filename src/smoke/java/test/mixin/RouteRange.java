package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import settingdust.async_structure_placer.WorldPlans;
import test.Route;

/** Change only prediction lead, candidate caps and the matching retention radius. */
@Mixin(value = WorldPlans.class, remap = false)
abstract class RouteRange {
    @ModifyConstant(method = {"rankedTargets", "targets"}, constant = @Constant(intValue = 64), require = 4, allow = 4)
    private int asp$limit(int original) { return Route.range(original); }

    @ModifyConstant(method = "predict$lambda$0", constant = @Constant(intValue = 64), require = 1, allow = 1)
    private static int asp$retention(int original) { return Route.range(original); }
}