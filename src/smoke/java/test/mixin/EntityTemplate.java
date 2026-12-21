package test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import test.EntityTimes;

@Mixin(net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.class)
abstract class EntityTemplate {
    @Inject(method = "createEntityIgnoreException", at = @At("HEAD"), require = 1)
    private static void create(net.minecraft.world.level.ServerLevelAccessor level, net.minecraft.nbt.CompoundTag tag,
                               CallbackInfoReturnable<?> ci) {
        EntityTimes.creating(tag.getString("id"));
    }

    @Inject(method = "createEntityIgnoreException", at = @At("RETURN"), require = 1)
    private static void created(CallbackInfoReturnable<?> ci) { EntityTimes.phase(null); }

    @Inject(method = "lambda$placeEntities$5", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/entity/Mob;finalizeSpawn(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/DifficultyInstance;Lnet/minecraft/world/entity/MobSpawnType;Lnet/minecraft/world/entity/SpawnGroupData;)Lnet/minecraft/world/entity/SpawnGroupData;"), require = 1)
    private static void finalizeSpawnBEFORE(CallbackInfo ci) { EntityTimes.phase("spawn"); }

    @Inject(method = "lambda$placeEntities$5", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/entity/Mob;finalizeSpawn(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/DifficultyInstance;Lnet/minecraft/world/entity/MobSpawnType;Lnet/minecraft/world/entity/SpawnGroupData;)Lnet/minecraft/world/entity/SpawnGroupData;"), require = 1)
    private static void finalizeSpawnAFTER(CallbackInfo ci) { EntityTimes.phase(null); }

    @Inject(method = "lambda$placeEntities$5", at = @At(value = "INVOKE", shift = At.Shift.BEFORE,
            target = "Lnet/minecraft/world/level/ServerLevelAccessor;addFreshEntityWithPassengers(Lnet/minecraft/world/entity/Entity;)V"), require = 1)
    private static void addFreshEntityWithPassengersBEFORE(CallbackInfo ci) { EntityTimes.phase("add"); }

    @Inject(method = "lambda$placeEntities$5", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/level/ServerLevelAccessor;addFreshEntityWithPassengers(Lnet/minecraft/world/entity/Entity;)V"), require = 1)
    private static void addFreshEntityWithPassengersAFTER(CallbackInfo ci) { EntityTimes.phase(null); }
}