package settingdust.async_structure_placer.v1_21.util

import net.minecraft.resources.ResourceLocation
import settingdust.async_structure_placer.util.MinecraftAdapter

class MinecraftAdapter : MinecraftAdapter {
    override fun id(namespace: String, path: String) = ResourceLocation.fromNamespaceAndPath(namespace, path)
}