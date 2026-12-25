package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.PlanOwner;
import settingdust.async_structure_placer.TemplateVersion;
import settingdust.async_structure_placer.WorldPlans;

@Mixin(ServerLevel.class)
abstract class LevelPlans implements PlanOwner {
    @Unique private volatile WorldPlans asp$plans;
    @Unique private Object asp$templateVersion;
    @Unique private boolean asp$closed;

    @Override public synchronized WorldPlans aspPlans() {
        if (asp$closed) throw new IllegalStateException("Level is closing");
        var level = (ServerLevel) (Object) this;
        var version = ((TemplateVersion) level.getStructureManager()).aspTemplateVersion();
        if (asp$plans == null) asp$plans = new WorldPlans(level);
        else if (version != asp$templateVersion) asp$plans.invalidatePredictions();
        asp$templateVersion = version;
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
        WorldPlans plans;
        synchronized (this) {
            asp$closed = true;
            plans = asp$plans;
        }
        if (plans != null) plans.close();
    }
}
