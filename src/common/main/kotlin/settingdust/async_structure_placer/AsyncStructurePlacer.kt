package settingdust.async_structure_placer

import org.apache.logging.log4j.LogManager
import settingdust.async_structure_placer.util.MinecraftAdapter

object AsyncStructurePlacer {
    const val ID = "async_structure_placer"

    @JvmField
    val LOGGER = LogManager.getLogger()

    init {
        AsyncStructurePlacerConfig.instance
    }

    fun id(path: String) = MinecraftAdapter.id(ID, path)
}