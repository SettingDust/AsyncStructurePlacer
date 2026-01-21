package settingdust.async_structure_placer.v1_21.asyncjigsaw

import settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawStructureType as BaseAsyncJigsawStructureType

/**
 * 1.21.1 implementation of async Jigsaw structure type
 */
class AsyncJigsawStructureType : BaseAsyncJigsawStructureType<AsyncJigsawStructure> {
    override fun codec() = AsyncJigsawStructure.MAP_CODEC
}
