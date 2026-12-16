package settingdust.async_structure_placer.neoforge.util

import net.neoforged.fml.loading.FMLLoader
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.fml.loading.LoadingModList
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.LoaderAdapter
import kotlin.io.path.div

class LoaderAdapter : LoaderAdapter {
    override val isClient: Boolean
        get() = FMLLoader.getDist().isClient

    override fun isModLoaded(modId: String) = LoadingModList.get().getModFileById(modId) != null

    override val configDir = FMLPaths.CONFIGDIR.get() / AsyncStructurePlacer.ID
}