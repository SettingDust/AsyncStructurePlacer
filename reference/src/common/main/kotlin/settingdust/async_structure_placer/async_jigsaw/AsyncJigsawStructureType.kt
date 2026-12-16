package settingdust.async_structure_placer.async_jigsaw

import net.minecraft.world.level.levelgen.structure.StructureType
import settingdust.async_structure_placer.util.ServiceLoaderUtil

/**
 * Async Jigsaw structure type interface - loaded via SPI
 */
interface AsyncJigsawStructureType<T : AsyncJigsawStructure> : StructureType<T> {

    companion object : AsyncJigsawStructureType<AsyncJigsawStructure> by ServiceLoaderUtil.findService()!!
}
