package settingdust.async_structure_placer.forge

import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.Entrypoint
import thedarkcolour.kotlinforforge.forge.MOD_BUS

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
        }
    }
}