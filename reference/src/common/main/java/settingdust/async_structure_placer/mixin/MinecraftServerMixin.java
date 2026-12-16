package settingdust.async_structure_placer.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import settingdust.async_structure_placer.structure_predictor.StructureTaskQueue;
import settingdust.async_structure_placer.util.AsyncStructureContext;

import java.util.function.BooleanSupplier;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Inject(method = "tickChildren", at = @At("TAIL"))
    private void async_structure_placer$tick(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        for (ServerLevel level : server.getAllLevels()) {
            StructureTaskQueue.tick(level);
        }
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void async_structure_placer$onStop(CallbackInfo ci) {
        AsyncStructureContext.INSTANCE.onWorldQuit();
    }
}
