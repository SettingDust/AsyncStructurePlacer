package settingdust.async_structure_placer.util

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess

/**
 * Adapter for chunk-related operations that differ across Minecraft versions
 */
interface ChunkAdapter {
    companion object : ChunkAdapter by ServiceLoaderUtil.findService()

    /**
     * Get empty chunk at the given position
     */
    fun getEmptyChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess?

    /**
     * Get chunk at STRUCTURE_STARTS phase
     */
    fun getStructureStartsChunk(level: ServerLevel, pos: ChunkPos, required: Boolean = true): ChunkAccess?

    /**
     * Check if chunk status is at or after STRUCTURE_STARTS
     */
    fun isStructureStartsOrAfter(chunk: ChunkAccess): Boolean
    
    /**
     * Check if chunk status is at or after FEATURES (structure placement stage)
     */
    fun isFeaturesOrAfter(chunk: ChunkAccess): Boolean
}
