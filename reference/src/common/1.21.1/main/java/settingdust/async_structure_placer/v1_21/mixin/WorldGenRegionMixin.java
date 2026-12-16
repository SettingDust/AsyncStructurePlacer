package settingdust.async_structure_placer.v1_21.mixin;

import kotlin.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.util.AsyncStructureContext;
import settingdust.async_structure_placer.util.BlockChangeRecord;
import settingdust.async_structure_placer.util.DimensionStructureContext;

import java.util.List;

@Mixin(WorldGenRegion.class)
public class WorldGenRegionMixin {
    @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z", at = @At("HEAD"))
    private void async_structure_placer$trackBlockChange(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<Boolean> cir) {
        if (AsyncStructureContext.INSTANCE.getPlacingFeatureLevel().get() != (Object) this) return;
        
        Pair<Structure, ChunkPos> context = AsyncStructureContext.INSTANCE.getCurrentGenerationContext().get();
        if (context == null) return;

        WorldGenRegion self = (WorldGenRegion) (Object) this;
        DimensionStructureContext dimContext = AsyncStructureContext.INSTANCE.get(self.getLevel().dimension().location());
        List<BlockChangeRecord> history = dimContext.getBlockPlacementHistory().get(context);
        
        if (history != null) {
            BlockState oldState = self.getBlockState(pos);
            synchronized (history) {
                history.add(new BlockChangeRecord(pos, oldState, state));
            }
        }
    }
}
