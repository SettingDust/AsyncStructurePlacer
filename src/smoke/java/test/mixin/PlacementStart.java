package test.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StructureStart.class)
abstract class PlacementStart {
    @Inject(method = "placeInChunk", at = @At("HEAD"), require = 1)
    private void track(CallbackInfo ci, @Local(argsOnly = true) ChunkPos pos,
                       @Local(argsOnly = true) net.minecraft.world.level.WorldGenLevel level) {
        var task = test.RouteQueue.CURRENT.get();
        if (task != null) task.placing(level, (StructureStart)(Object)this);
    }

    @Inject(method = "placeInChunk", at = @At("RETURN"), require = 1)
    private void placed(CallbackInfo ci) {
        var task = test.RouteQueue.CURRENT.get();
        if (task != null) task.placed();
    }

    @Inject(method = "placeInChunk", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V"), require = 1)
    private void postProcessBEFORE(CallbackInfo ci) { test.PlacementTimes.enter(2); }

    @Inject(method = "placeInChunk", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V"), require = 1)
    private void postProcessAFTER(CallbackInfo ci) { test.PlacementTimes.leave(2, 0); }

    @Inject(method = "placeInChunk", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/levelgen/structure/Structure;afterPlace(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;)V"), require = 1)
    private void afterPlaceBEFORE(CallbackInfo ci) { test.PlacementTimes.enter(6); }

    @Inject(method = "placeInChunk", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/levelgen/structure/Structure;afterPlace(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;)V"), require = 1)
    private void afterPlaceAFTER(CallbackInfo ci) { test.PlacementTimes.leave(6, 0); }
}
