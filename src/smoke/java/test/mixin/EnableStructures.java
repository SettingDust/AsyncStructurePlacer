package test.mixin;

import net.minecraft.gametest.framework.GameTestServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(GameTestServer.class)
abstract class EnableStructures {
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
