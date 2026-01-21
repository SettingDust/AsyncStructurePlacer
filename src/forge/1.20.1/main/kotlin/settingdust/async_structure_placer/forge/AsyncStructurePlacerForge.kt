package settingdust.async_structure_placer.forge

import dev.nyon.klf.MOD_BUS
import net.minecraft.core.registries.Registries
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent
import net.minecraftforge.registries.RegisterEvent
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.AsyncStructurePlacerStructureTypes
import settingdust.async_structure_placer.util.Entrypoint

@Mod(AsyncStructurePlacer.ID)
object AsyncStructurePlacerForge {
    init {
        requireNotNull(AsyncStructurePlacer)
        Entrypoint.construct()
        MOD_BUS.apply {
            addListener<FMLCommonSetupEvent> {
                Entrypoint.init()
            }
            addListener<FMLClientSetupEvent> { Entrypoint.clientInit() }
            addListener<RegisterEvent> { event ->
                when (event.registryKey) {
                    Registries.STRUCTURE_TYPE -> AsyncStructurePlacerStructureTypes.register { id, structureType ->
                        event.register(Registries.STRUCTURE_TYPE, id) { structureType }
                    }

                    else -> {}
                }
            }
        }
    }
}