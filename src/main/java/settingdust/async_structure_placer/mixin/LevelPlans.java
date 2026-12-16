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
    @Unique private final java.util.Map<java.util.UUID, net.minecraft.world.level.ChunkPos> asp$previous = new java.util.HashMap<>();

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
        var current = new java.util.HashMap<java.util.UUID, net.minecraft.world.level.ChunkPos>();
        var speeds = new java.util.LinkedHashMap<net.minecraft.world.level.ChunkPos, Integer>();
        for (var player : level.players()) {
            var pos = player.chunkPosition();
            var old = asp$previous.get(player.getUUID());
            current.put(player.getUUID(), pos);
            int speed = old == null ? 1 : Math.clamp(pos.getChessboardDistance(old), 1, 8);
            speeds.merge(pos, speed, Math::max);
        }
        asp$previous.clear();
        asp$previous.putAll(current);
        aspPlans().predict(speeds);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void asp$close(CallbackInfo ci) {
        if (asp$plans != null) asp$plans.close();
    }
}
