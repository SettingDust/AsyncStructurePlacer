package settingdust.async_structure_placer.neoforge

import net.neoforged.fml.common.Mod
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawStructureType
import settingdust.async_structure_placer.util.Entrypoint
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS

@Mod(AsyncStructurePlacer.ID)
object AsyncStructurePlacerNeoForge {
    init {
        requireNotNull(AsyncStructurePlacer)
        AsyncJigsawStructureType.register()
        Entrypoint.construct()
        MOD_BUS.apply {
            addListener<FMLCommonSetupEvent> {
                Entrypoint.init()
            }
            addListener<FMLClientSetupEvent> { Entrypoint.clientInit() }
        }
    }
}