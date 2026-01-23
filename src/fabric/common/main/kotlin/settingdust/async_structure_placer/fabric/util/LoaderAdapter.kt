package settingdust.async_structure_placer.fabric.util

import net.fabricmc.api.EnvType
import net.fabricmc.loader.api.FabricLoader
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.LoaderAdapter
import kotlin.io.path.div

class LoaderAdapter : LoaderAdapter {
    override val isClient = FabricLoader.getInstance().environmentType === EnvType.CLIENT

    override fun isModLoaded(modId: String) = FabricLoader.getInstance().isModLoaded(modId)

    override val configDir = FabricLoader.getInstance().configDir / AsyncStructurePlacer.ID
}