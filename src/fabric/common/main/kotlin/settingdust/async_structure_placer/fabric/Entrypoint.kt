package settingdust.async_structure_placer.fabric

import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.AsyncStructurePlacerStructureTypes
import settingdust.async_structure_placer.util.Entrypoint

object AsyncStructurePlacerFabric {
    init {
        requireNotNull(AsyncStructurePlacer)
        Entrypoint.construct()
    }

    fun init() {
        AsyncStructurePlacerStructureTypes.register { id, structureType ->
            Registry.register(BuiltInRegistries.STRUCTURE_TYPE, id, structureType)
        }
        Entrypoint.init()
    }

    fun clientInit() {
        Entrypoint.clientInit()
    }
}
