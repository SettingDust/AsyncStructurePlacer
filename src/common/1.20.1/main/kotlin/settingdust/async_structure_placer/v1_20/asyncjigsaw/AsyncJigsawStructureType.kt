package settingdust.async_structure_placer.v1_20.asyncjigsaw

import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawStructureType as BaseAsyncJigsawStructureType

/**
 * 1.20.1 implementation of async Jigsaw structure type
 */
class AsyncJigsawStructureType : BaseAsyncJigsawStructureType<AsyncJigsawStructure> {
    companion object {
        val CODEC = AsyncJigsawStructure.MAP_CODEC.codec()
    }
    override fun codec() = CODEC
}
