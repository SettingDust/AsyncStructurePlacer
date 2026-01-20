package settingdust.async_structure_placer.fabric

import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.Entrypoint

object AsyncStructurePlacerFabric {
    init {
        requireNotNull(AsyncStructurePlacer)
        Entrypoint.construct()
    }

    fun init() {
        Entrypoint.init()
    }

    fun clientInit() {
        Entrypoint.clientInit()
    }
}
