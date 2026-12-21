package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import test.PlacementTimes;

@Mixin(value = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.class)
abstract class PlacementTemplate {

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;updateShapeAtEdge(Lnet/minecraft/world/level/LevelAccessor;ILnet/minecraft/world/phys/shapes/DiscreteVoxelShape;III)V"), require = 1)
    private void edgeBEFORE(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(7);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;updateShapeAtEdge(Lnet/minecraft/world/level/LevelAccessor;ILnet/minecraft/world/phys/shapes/DiscreteVoxelShape;III)V"), require = 1)
    private void edgeAFTER(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(7, 0);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/block/Block;updateFromNeighbourShapes(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"), require = 1)
    private void neighborBEFORE(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(8);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/block/Block;updateFromNeighbourShapes(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"), require = 1)
    private void neighborAFTER(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(8, 0);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;placeEntities(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Mirror;Lnet/minecraft/world/level/block/Rotation;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Z)V"), require = 1)
    private void entityBEFORE(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(9);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;placeEntities(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Mirror;Lnet/minecraft/world/level/block/Rotation;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Z)V"), require = 1)
    private void entityAFTER(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(9, 0);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/block/state/BlockState;mirror(Lnet/minecraft/world/level/block/Mirror;)Lnet/minecraft/world/level/block/state/BlockState;"), require = 1)
    private void mirrorBEFORE(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(10);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/block/state/BlockState;mirror(Lnet/minecraft/world/level/block/Mirror;)Lnet/minecraft/world/level/block/state/BlockState;"), require = 1)
    private void mirrorAFTER(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(10, 0);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/block/state/BlockState;rotate(Lnet/minecraft/world/level/block/Rotation;)Lnet/minecraft/world/level/block/state/BlockState;"), require = 1)
    private void rotateBEFORE(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(11);
    }

    @Inject(method = "placeInWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/block/state/BlockState;rotate(Lnet/minecraft/world/level/block/Rotation;)Lnet/minecraft/world/level/block/state/BlockState;"), require = 1)
    private void rotateAFTER(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(11, 0);
    }

    @Inject(method = "placeInWorld", at = @At("HEAD"), require = 1)
    private void placeInWorldHEAD(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.enter(3);
    }
    @Inject(method = "placeInWorld", at = @At("RETURN"), require = 1)
    private void placeInWorldRETURN(CallbackInfoReturnable<Boolean> ci) {
        PlacementTimes.leave(3, 0);
    }
    @Inject(method = "processBlockInfos", at = @At("HEAD"), require = 1)
    private static void processBlockInfosHEAD(CallbackInfoReturnable<java.util.List<?>> ci) {
        PlacementTimes.enter(4);
    }
    @Inject(method = "processBlockInfos", at = @At("RETURN"), require = 1)
    private static void processBlockInfosRETURN(CallbackInfoReturnable<java.util.List<?>> ci) {
        PlacementTimes.leave(4, 0);
    }
}