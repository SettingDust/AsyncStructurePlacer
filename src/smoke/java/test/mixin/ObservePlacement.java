package test.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import test.Probe;

@Mixin(StructureStart.class)
abstract class ObservePlacement {
    @Shadow @Final private PiecesContainer pieceContainer;

    @ModifyArg(method = "placeInChunk", index = 6, require = 1, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V"))
    private BlockPos pivot(BlockPos pivot, @Local(argsOnly = true) ChunkPos pos) {
        if (Probe.placing(this, pos)) {
            var root = pieceContainer.pieces().getFirst().getBoundingBox();
            var center = root.getCenter();
            if (!pivot.equals(new BlockPos(center.getX(), root.minY(), center.getZ())))
                throw new AssertionError("placement pivot changed " + pivot);
            Probe.pivotChecked = true;
        }
        return pivot;
    }

    @ModifyArg(method = "placeInChunk", index = 6, require = 1, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/structure/Structure;afterPlace(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;)V"))
    private PiecesContainer container(PiecesContainer pieces, @Local(argsOnly = true) ChunkPos pos) {
        if (Probe.placing(this, pos)) {
            if (pieces != pieceContainer || pieces.pieces() != Probe.placementStart.getPieces())
                throw new AssertionError("afterPlace lost original pieces");
            Probe.containerChecked = true;
        }
        return pieces;
    }
}
