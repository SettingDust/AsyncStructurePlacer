package settingdust.async_structure_placer.v1_21.util

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.levelgen.RandomState
import settingdust.async_structure_placer.util.MinecraftAdapter

class MinecraftAdapter : MinecraftAdapter {
    override fun id(namespace: String, path: String) = ResourceLocation.fromNamespaceAndPath(namespace, path)

    override fun getRandomState(level: ServerLevel): RandomState {
        return level.chunkSource.generatorState.randomState()
    }
}