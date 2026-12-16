package settingdust.async_structure_placer.forge.util

import net.minecraftforge.fml.loading.FMLLoader
import net.minecraftforge.fml.loading.FMLPaths
import net.minecraftforge.fml.loading.LoadingModList
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.LoaderAdapter
import kotlin.io.path.div

class LoaderAdapter : LoaderAdapter {
    override val isClient: Boolean
        get() = FMLLoader.getDist().isClient

    override fun isModLoaded(modId: String) = LoadingModList.get().getModFileById(modId) != null

    override val configDir = FMLPaths.CONFIGDIR.get() / AsyncStructurePlacer.ID
}