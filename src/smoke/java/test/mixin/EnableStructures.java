package test.mixin;

import net.minecraft.gametest.framework.GameTestServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(GameTestServer.class)
abstract class EnableStructures {
    @com.llamalad7.mixinextras.injector.ModifyExpressionValue(method = "lambda$create$1", require = 1,
            at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/levelgen/presets/WorldPresets;FLAT:Lnet/minecraft/resources/ResourceKey;"))
    private static net.minecraft.resources.ResourceKey<?> terrain(net.minecraft.resources.ResourceKey<?> preset) {
        return test.ExpiryTrial.ENABLED || Boolean.getBoolean("asp.noiseRoute")
                ? net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL : preset;
    }

    // GameTestServer uses the sorted repository IDs. Put the fixture above vanilla.
    @ModifyArg(method = "create", index = 0, require = 1, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/DataPackConfig;<init>(Ljava/util/List;Ljava/util/List;)V"))
    private static java.util.List<String> order(java.util.List<String> ids) {
        if (!ids.remove("file/extended")) throw new AssertionError(ids);
        ids.add("file/extended");
        return ids;
    }

    @ModifyArg(method = "<clinit>", index = 1, require = 1, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/WorldOptions;<init>(JZZ)V"))
    private static boolean enable(boolean value) { return true; }
}
