package settingdust.async_structure_placer.mixin;

import java.util.List;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import settingdust.async_structure_placer.JigsawStructureAccess;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.JigsawPlanner;

@Mixin(JigsawStructure.class)
abstract class JigsawLimits implements JigsawStructureAccess {
    private static final int ASP_MAX_DISTANCE = 512;

    @Shadow @Final private int maxDistanceFromCenter;
    @Shadow @Final private int maxDepth;
    @Shadow @Final private Holder<StructureTemplatePool> startPool;
    @Shadow @Final private Optional<ResourceLocation> startJigsawName;
    @Shadow @Final private List<PoolAliasBinding> poolAliases;
    @Shadow @Final private HeightProvider startHeight;
    @Shadow @Final private Optional<Heightmap.Types> projectStartToHeightmap;
    @Shadow @Final private boolean useExpansionHack;
    @Shadow @Final private DimensionPadding dimensionPadding;
    @Shadow @Final private LiquidSettings liquidSettings;

    @Override public int aspDistance() { return maxDistanceFromCenter; }
    @Override public int aspDepth() { return maxDepth; }
    @Override public Holder<StructureTemplatePool> aspPool() { return startPool; }
    @Override public Optional<ResourceLocation> aspAnchor() { return startJigsawName; }
    @Override public HeightProvider aspStartHeight() { return startHeight; }
    @Override public Optional<Heightmap.Types> aspProjection() { return projectStartToHeightmap; }
    @Override public boolean aspExpansionHack() { return useExpansionHack; }
    @Override public DimensionPadding aspPadding() { return dimensionPadding; }
    @Override public LiquidSettings aspLiquids() { return liquidSettings; }

    @Inject(method = "findGenerationPoint", at = @At("HEAD"), cancellable = true, require = 1)
    private void asp$plan(Structure.GenerationContext input,
                          CallbackInfoReturnable<Optional<Structure.GenerationStub>> result) {
        if (input.validBiome() instanceof JigsawPlanner planner) result.setReturnValue(planner.plan(input));
    }
    @Override public List<PoolAliasBinding> aspAliases() { return poolAliases; }

    @ModifyConstant(method = "lambda$static$10", constant = @Constant(intValue = 128))
    private static int asp$distance(int original) { return ASP_MAX_DISTANCE; }

    @ModifyConstant(method = "lambda$static$10", constant = @Constant(intValue = 20))
    private static int asp$depth(int original) { return 64; }

    @ModifyConstant(method = "verifyRange", constant = @Constant(intValue = 128))
    private static int asp$withTerrain(int original) { return ASP_MAX_DISTANCE + 12; }
}
