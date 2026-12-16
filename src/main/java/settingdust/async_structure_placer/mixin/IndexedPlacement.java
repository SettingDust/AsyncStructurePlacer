package settingdust.async_structure_placer.mixin;

import com.llamalad7.mixinextras.injector.ModifyReceiver;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import settingdust.async_structure_placer.IndexedStart;
import settingdust.async_structure_placer.PieceIndex;

import java.util.List;

@Mixin(StructureStart.class)
abstract class IndexedPlacement implements IndexedStart {
    @Unique private PieceIndex asp$index;

    @Override public void aspSetPieceIndex(PieceIndex index) { asp$index = index; }
    @Override public PieceIndex aspPieceIndex() { return asp$index; }

    // Keep the original first piece as the pivot and the full container for afterPlace.
    @ModifyReceiver(method = "placeInChunk", at = @At(value = "INVOKE",
        target = "Ljava/util/List;iterator()Ljava/util/Iterator;"), require = 1, allow = 1)
    private List<StructurePiece> asp$candidates(List<StructurePiece> pieces, @Local(argsOnly = true) BoundingBox clip) {
        return asp$index == null ? pieces : asp$index.candidates(pieces, clip);
    }
}
