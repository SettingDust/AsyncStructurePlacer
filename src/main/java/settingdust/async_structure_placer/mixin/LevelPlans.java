package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.PlanOwner;
import settingdust.async_structure_placer.WorldPlans;

@Mixin(ServerLevel.class)
abstract class LevelPlans implements PlanOwner {
    @Unique private volatile WorldPlans asp$plans;
    @Unique private Object asp$resources;

    @Override public synchronized WorldPlans aspPlans() {
        var level = (ServerLevel) (Object) this;
        var resources = level.getServer().getResourceManager();
        if (asp$plans == null) asp$plans = new WorldPlans(level);
        else if (resources != asp$resources) asp$plans.invalidatePredictions();
        asp$resources = resources;
        return asp$plans;
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    private void asp$predict(java.util.function.BooleanSupplier hasTime, CallbackInfo ci) {
        var level = (ServerLevel) (Object) this;
        var server = level.getServer();
        if (server.getTickCount() % 20 != 0 || !server.getWorldData().worldGenOptions().generateStructures()) return;
        if (level.players().isEmpty() && asp$plans == null) return;
        var positions = new java.util.LinkedHashSet<net.minecraft.world.level.ChunkPos>();
        for (var player : level.players()) positions.add(player.chunkPosition());
        aspPlans().predict(positions);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void asp$close(CallbackInfo ci) {
        if (asp$plans != null) asp$plans.close();
    }
}
