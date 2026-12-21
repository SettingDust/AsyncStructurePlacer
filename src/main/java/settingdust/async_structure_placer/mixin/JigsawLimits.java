package settingdust.async_structure_placer.mixin;

import java.util.List;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import settingdust.async_structure_placer.JigsawStructureAccess;

@Mixin(JigsawStructure.class)
abstract class JigsawLimits implements JigsawStructureAccess {
    private static final int ASP_MAX_DISTANCE = 2048;

    @Shadow @Final private int maxDistanceFromCenter;
    @Shadow @Final private int maxDepth;
    @Shadow @Final private Holder<StructureTemplatePool> startPool;
    @Shadow @Final private Optional<ResourceLocation> startJigsawName;
    @Shadow @Final private List<PoolAliasBinding> poolAliases;

    @Override public int aspDistance() { return maxDistanceFromCenter; }
    @Override public int aspDepth() { return maxDepth; }
    @Override public Holder<StructureTemplatePool> aspPool() { return startPool; }
    @Override public boolean aspNamedAnchor() { return startJigsawName.isPresent(); }
    @Override public List<PoolAliasBinding> aspAliases() { return poolAliases; }

    @ModifyConstant(method = "lambda$static$10", constant = @Constant(intValue = 128))
    private static int asp$distance(int original) { return ASP_MAX_DISTANCE; }

    @ModifyConstant(method = "lambda$static$10", constant = @Constant(intValue = 20))
    private static int asp$depth(int original) { return 256; }

    @ModifyConstant(method = "verifyRange", constant = @Constant(intValue = 128))
    private static int asp$withTerrain(int original) { return ASP_MAX_DISTANCE + 12; }
}
