package test.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.*;
import test.MansionTrial;

@Mixin(value = WorldPlans.class, remap = false)
abstract class MansionCatalog {

    @ModifyReturnValue(method = "prepareStarts", at = @At("RETURN"), require = 1)
    private java.util.concurrent.CompletableFuture<List<net.minecraft.world.level.levelgen.structure.StructureStart>>
    observeStarts(java.util.concurrent.CompletableFuture<List<net.minecraft.world.level.levelgen.structure.StructureStart>> future,
           net.minecraft.world.level.chunk.ChunkAccess chunk, settingdust.async_structure_placer.PlanCache<?, ?>.Starts owners,
           @org.spongepowered.asm.mixin.injection.Coerce Object catalog) {
        return test.DemandTrial.observeStarts(chunk, future);
    }

    // Only the vanilla control world opts out. All other worlds use the production catalog.
    @ModifyReturnValue(method = "analyzeGroups", at = @At("RETURN"), require = 1)
    private List<?> control(List<?> groups) {
        return MansionTrial.planning() ? groups : List.of();
    }

    // Force storage only in the separate extended fixture. Leave local eligibility and radius intact.
    @ModifyArg(method = "analyzeGroups", index = 3, require = 1, at = @At(value = "INVOKE",
            target = "Lsettingdust/async_structure_placer/WorldPlans$Group;<init>(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/world/level/levelgen/structure/StructureSet;Lnet/minecraft/world/level/levelgen/structure/placement/RandomSpreadStructurePlacement;Ljava/util/List;Z)V"))
    private List<StructureProfile> extendedFixture(List<StructureProfile> profiles) {
        if (test.LocalMansions.ENABLED || test.DemandTrial.ENABLED || !profiles.isEmpty()) return profiles;
        return List.of(new StructureProfile(0, 144, new RootBounds(0, 0), 0, false));
    }
}
