package settingdust.async_structure_placer

import org.apache.logging.log4j.LogManager
import settingdust.async_structure_placer.util.MinecraftAdapter
import settingdust.async_structure_placer.util.ServiceLoaderUtil

object AsyncStructurePlacer {
    const val ID = "async_structure_placer"

    val LOGGER = LogManager.getLogger()

    fun id(path: String) = MinecraftAdapter.id(ID, path)
}