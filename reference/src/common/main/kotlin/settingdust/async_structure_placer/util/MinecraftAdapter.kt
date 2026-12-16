package settingdust.async_structure_placer.util

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.levelgen.RandomState

interface MinecraftAdapter {
    companion object : MinecraftAdapter by ServiceLoaderUtil.findService()!!

    fun id(namespace: String, path: String): ResourceLocation

    fun getRandomState(level: ServerLevel): RandomState
}